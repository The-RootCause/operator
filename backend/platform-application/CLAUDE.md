# CLAUDE.md — platform-application

Use-case/orchestration layer: the only module that touches `platform-persistence`,
`platform-langchain4j`, `platform-syncintegration`, and `platform-github-sync` all at once. See
[backend/CLAUDE.md](../CLAUDE.md)'s module graph — `platform-api` depends only on this module, so
this is where persistence entities/enums get converted to domain records/Strings before anything
reaches a controller (the root-documented `platform-api` isolation rule is enforced from this side).

## Dependency rules

Depends on `platform-domain`, `platform-persistence`, `platform-langchain4j`,
`platform-syncintegration`, `platform-github-sync`. Several of those declare their own frameworky
deps as Gradle `implementation` (not `api`), so this module's `build.gradle.kts` re-declares a
handful of them explicitly (`spring-boot-starter-data-jpa`, the `langchain4j-bom` platform +
`langchain4j`/`langchain4j-open-ai`, `github-api`, `spring-tx`, `jackson-databind`) — each with a
comment explaining exactly which type needed it visible on this module's own compile classpath. If
you get a "cannot find symbol" here for a type that clearly comes from a dependency module, check
whether that module declared it `implementation` and add the same redeclaration pattern rather than
promoting the upstream module's dependency to `api` (keeps encapsulation the way the module graph
intends).

## Conventions

- **Package layout is by concern, not by entity** (there is no `query/` grab-bag any more). Naming:
  a class that only reads keeps the `*QueryService` name; one that also creates/updates/deletes is a
  plain `*Service`. DTO records (`*Summary`, `*Detail`, `*View`, `*Entry`) live next to the service
  that returns them and keep their names (they are OpenAPI schema names). Package map:
  - `agent/` — `AgentQueryService`, `AgentGraphQueryService`, `AgentReachabilityQueryService`,
    `AgentRelationsService`, `AgentToolGrantService`, `SubagentEdgeService`,
    `AgentKnowledgeBaseLinkService`, `RelationWriteResult`, model-ref resolvers.
  - `environment/` — `EnvironmentService` (create/fork/main agent; `EnvironmentSummary`,
    `EnvironmentSyncSummary`), `EnvironmentDeletionService`, `EnvironmentProtectionService`,
    `EnvironmentVariableService` (+ `EnvironmentVariableSummary`), `StateVariableService` (+
    `StateVariableSummary`; the declarative `state_variable_declarations` registry — CRUD, not the
    runtime `conversation_state` store; see `platform-langchain4j/CLAUDE.md`'s "Variable system").
  - `org/` — `OrganizationService` (+ `OrganizationSummary`), `GitHubAppConfigService` (+
    `GitHubAppConfigSummary`; the per-organization GitHub App config).
  - `project/` — `ProjectService` (+ `ProjectSummary`).
  - `apikey/` — `ApiKeyService` (crypto) + `ApiKeyManagementService` (DTO shaping + audit,
    `ApiKeySummary`); `RuntimeApiKeyService` (crypto/auth) + `RuntimeApiKeyManagementService`
    (`RuntimeApiKeySummary`), `RuntimeApiKeyUsageTracker`.
  - `knowledge/` — `KnowledgeBaseQueryService` (+ `KnowledgeBaseSummary`, `KnowledgeBaseDetail`,
    `KbSourceView`), ingestion, retrieval, sources.
  - `conversation/` — `ConversationService` (list/timeline/metadata patch), `TimelineEvent`,
    `TraceJsonFields`, `ToolCallHistoryQueryService` (+ `ToolCallHistoryEntry`). `chat/` is the
    turn-execution side.
  - `audit/` — `AuditService`, `AuditLogQueryService` (+ `AuditLogEntry`).
  - `sync/` — `GitSyncEventHandler`, `ConflictNotificationServiceImpl`, `SyncConflictService`,
    resync. `traffic/` — `TrafficSplitService` (+ `TrafficSplitSummary`), `TrafficSplitResolver`.
    `tool/` — `ToolQueryService`, `ToolTestRunService` (backs `POST /api/v1/tools/test-run`).
  - `config/` — every typed `@ConfigurationProperties` record this module reads (`PlatformProperties`,
    `RuntimeProperties`, `FunctionsProperties`, `GitLabProperties`, ...; the full table is in
    `backend/CLAUDE.md` "Configuration"). Services take the record as a constructor parameter;
    there is no `@Value` in this module. Unit tests build records with the canonical constructor or
    `config.TestProperties.defaults/bind` (test sources, binds like Boot so defaults come from the record).
  - `gitprovider/` — provider-neutral git-host wiring: `GitSyncBeansConfig` (`GitProviderRegistry`,
    `GitWriteService`, YAML parser/serializer, `SemanticDiffService`, `BranchSyncCoordinator`),
    `GitProviderAdapterBeansConfig` (GitLab/Gitea adapters), `GitHostUrls`, `GitWebhookRegistrationService`/`Result`,
    `GitWebhookStartupRegistrar`, and the port implementations `EnvironmentLookupImpl`,
    `GitWebhookSecretResolverImpl`, `WebhookDeliveryDeduplicationServiceImpl`.
    `gitprovider/github/` — GitHub-only: `GitHubSyncBeansConfig` (GitHub App beans, the
    `GitHubProviderAdapter`, the GitHub webhook handlers, `EnvironmentMergeService`,
    `ProjectRepositoryProvisioner`), `GitHubInstallationResolverImpl`, `OrgAwareGitHubAppCredentialsProvider`.
  - `gitwrite/` (`GitChangeProposalService` facade → per-type `*DefinitionWriter`s →
    `DefinitionWriteService` — the UI write path documented in root `backend/CLAUDE.md`'s "Where
    the UI write path lives"), `gitless/`, `merge/`, `definition/` (the definition-type registry,
    see backend/CLAUDE.md), `modelconfig/`, `crypto/` (`AesGcmCipher` — extracted out of
    `apikey/ApiKeyService` so `environment_variables.value` reuses the exact same AES-256-GCM
    cipher/secret for `is_secret = true` rows rather than a second encryption scheme), `variables/`
    (`ToolVariablesPortImpl` — implements `platform-langchain4j`'s `ToolVariablesPort`, see below),
    `authz/`, `chat/`, `identity/` (plain Spring Security identity: `PlatformPrincipal`/
    `PlatformUserDetails`/`PlatformOidcUser`, `PlatformUserDetailsService`, `UserAccountService`,
    `MembershipService` + `OrgRole`, `LoginAttemptService` (lockout via auth events),
    `OrgScopeResolver`, `OrgSsoConfigService` + `OidcDiscoveryClient` +
    `DbClientRegistrationRepository`, `SsoProvisioningService` (JIT), `IdentityBeansConfig`
    (PasswordEncoder), `DevOrgSeeder`).
- **This is where the inversion happens for both sync modules — and now for `platform-langchain4j`'s
  tool-variable port too**: `platform-syncintegration` defines
  `EnvironmentSyncListener`/`ConflictNotificationPort`/`EnvironmentLookup`/
  `DeliveryDeduplicationPort`/`GitWebhookSecretResolver`, `platform-github-sync` defines
  `GitHubInstallationResolver`, and
  `platform-langchain4j` defines `ToolVariablesPort` — none of those lower-level modules may depend
  on persistence, so this module implements all of them against real repositories:
  `sync/GitSyncEventHandler` (`EnvironmentSyncListener`),
  `sync/ConflictNotificationServiceImpl` (`ConflictNotificationPort`),
  `gitprovider/EnvironmentLookupImpl` (`EnvironmentLookup`),
  `gitprovider/WebhookDeliveryDeduplicationServiceImpl` (`DeliveryDeduplicationPort`),
  `gitprovider/GitWebhookSecretResolverImpl` (`GitWebhookSecretResolver`),
  `gitprovider/github/GitHubInstallationResolverImpl` (`GitHubInstallationResolver`),
  `variables/ToolVariablesPortImpl` (`ToolVariablesPort` — backed by
  `environment/EnvironmentVariableService` for `vars` and `ConversationStateRepository` for `state`).
  When adding a new port to any lower module, its implementation belongs here, not in
  `platform-bootstrap`.
- **`GitProviderPort` bean wiring is the one exception to "implement the port here"**: the port
  itself (`com.platform.sync.git`, in `platform-syncintegration`) is implemented by adapter
  modules (`platform-github-sync`'s `GitHubProviderAdapter`, `platform-gitlab-sync`'s
  `GitLabProviderAdapter`, `platform-gitea-sync`'s `GiteaProviderAdapter`), not by this module —
  this module only *wires the beans* (`gitprovider/github/GitHubSyncBeansConfig` builds the GitHub
  adapter, `gitprovider/GitProviderAdapterBeansConfig` the GitLab/Gitea ones from
  `GitLabProperties`/`GiteaProperties`, and `gitprovider/GitSyncBeansConfig` builds
  `GitProviderRegistry` from every `GitProviderPort` bean Spring finds). See `backend/CLAUDE.md`'s "GitProviderPort" section for the full design.
- **Pushed repo → project** (`gitprovider/EnvironmentLookupImpl`,
  `gitprovider/github/GitHubInstallationResolverImpl`, `gitprovider/GitWebhookSecretResolverImpl`) is an indexed, case-insensitive query
  (`ProjectRepository.findByRepoOnProvider` / `findByRepo` /
  `findFirstByGithubInstallationIdOrderByCreatedAtAsc`, indexes from `V13_3`). Never go back to
  `findAll()` + an in-memory filter for a per-request lookup.
