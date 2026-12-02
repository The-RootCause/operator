# CLAUDE.md — backend

Java 21, Spring Boot, multi-module Gradle. REST API at `/api/v1/**`; Voiceflow-compatible runtime
at `/state/**` and `/v4/**`; git push webhooks at `/webhooks/**`. Host port `28080` (host-run
default and the compose-published port); inside the container it listens on `8080`. The V4
Socket.IO runtime has its own port (`28082`, container `8082`).

**Versions live in `gradle/libs.versions.toml`** (version catalog; build scripts use `libs.*` /
`alias(libs.plugins.*)`). BOM-managed libraries stay unversioned there; BOMs are `platform(libs.x.bom.get())`.

Feature docs (the contract lives there; this file keeps implementation rules and gotchas):
[functions](../docs/functions.md), [agent routing](../docs/agent-routing.md),
[skills](../docs/skills.md), [reply guardrails](../docs/reply-guardrails.md),
[prompt caching](../docs/prompt-caching.md), [retrieval](../docs/retrieval.md),
[system variables](../docs/system-variables.md), [transcript translation](../docs/transcript-translation.md),
[Voiceflow V4 compatibility](../docs/voiceflow-v4-compat.md),
[models & data connections](../docs/integrations-contract.md). Auth API and route security:
[infra/CLAUDE.md](../infra/CLAUDE.md) "Auth API". Each module has its own `CLAUDE.md`.

## Module graph (enforced by Gradle — don't fight it)

```
platform-domain (framework-free)
  ← platform-persistence / platform-langchain4j / platform-syncintegration
    ← platform-application
      ← platform-api
        ← platform-bootstrap
platform-github-sync  (depends only on platform-domain + platform-syncintegration)
platform-gitlab-sync  (depends only on platform-domain + platform-syncintegration)
platform-gitea-sync   (depends only on platform-domain + platform-syncintegration)
```

`platform-syncintegration` is the provider-neutral sync layer: the ports and their DTOs
(`com.platform.sync`, `sync.git`, `sync.definition`) plus the engine pieces every provider shares —
`sync.parsing` (`YamlConfigFileParser`, `SkillMarkdown`, `GitBlobShaCalculator`), `sync.serialize`
(`YamlEntitySerializer`), `sync.diff` (`SemanticDiffService`), `sync.write` (`GitWriteService`,
`CorrelationTrailer`) and `sync.webhook` (`BranchSyncCoordinator`, `GitProviderWebhookController`,
`PushEvent`, `ProviderPushPayloads`, `GitWebhookSecretVerifier`, and the `EnvironmentLookup`/
`DeliveryDeduplicationPort`/`GitWebhookSecretResolver` ports). It never depends on persistence.
The `platform-*-sync` modules hold only their provider's adapter (+ for GitHub: App auth,
provisioning, the GitHub webhook controller/handlers and the GitHub-only atomic merge).
`platform-application`'s package map is in its own `CLAUDE.md`.

**`platform-api` must never depend on `platform-persistence` or any `platform-*-sync` module
directly.** Persistence entities/enums get converted to domain records/Strings at the
`platform-application` layer; controllers only ever see `platform-domain` types and
`platform-application` service return values.

## Domain model

Definitions are files per entity, each with a stable `id` independent of filename/slug (the merge
engine's semantic diff depends on it): `agents/<slug>/agent.yaml`, `tools/<slug>/tool.yaml`,
`functions/<slug>/function.yaml`, `knowledge/<slug>/kb.yaml`, `skills/<slug>/SKILL.md` (+
`references/*.md`). Playbooks were removed (V12_3 drops the table; superseded by Functions and
Skills). For a git-backed project they live in the environment's branch; a
**gitless** project (no git host) keeps the same files in a virtual repository
(`environment_documents`, V13_2) behind `GitProviderPort` (`gitless/GitlessRepositoryAdapter`,
`GitProvider.GITLESS`; `gitwrite/GitRefs` resolves any project's repo/branch), so every write is the
git path (`GitWriteService`, blob-sha version tokens, never a PR; a protected gitless environment
refuses UI writes and takes merges only) and fork/diff/merge work on
canonical documents (`gitless/DefinitionDocuments`, `merge/gitless/*`, merge bases in
`environment_merge_bases`; docs/gitless.md). Either way the Postgres
tables are the queryable index the runtime reads; every git-backed row carries `source_commit_sha` +
`sync_status enum(CLEAN,DIRTY,CONFLICT)`.

Postgres-only (never git-tracked): orgs/projects/environments, users/sessions, `api_keys`
(encrypted), `runtime_api_keys` (hashed), model/vector-database/reranker connections,
`conversations`/`conversation_messages`, `agent_execution_traces`, `audit_log`, `sync_conflicts`,
`environment_variables` *values* (`{{vars.*}}`, `is_secret` rows AES-encrypted), `conversation_state`
(`{{state.*}}`), function runs, grant/link/edge rows
(`agent_tool_grants`, `agent_subagent_edges`, `agent_knowledge_base_links`).

`state_variable_declarations` is deliberately a different table from `conversation_state`: a
declaration holds metadata (`key`, `type`, `description?`, `defaultValue?`), not a live value. The
only place they meet is `ChatExecutionService.startConversation` (`chat/ConversationStarter`),
which seeds a new conversation's state from the defaults overlaid with the caller's initial
`state` — only at creation, never on a running conversation. CRUD: `/api/v1/environments/{envId}/state-variables`.

**Environment declarations are definition types** (docs/environment-declarations.md):
`state/variables.yaml` (state declarations), `variables.yaml` (variable schema: key, type, secret
flag, description — never values) and `project.yaml` (`main_agent: <slug>`), singleton kinds
(`SingletonDefinitionKind` / `SingletonDefinitionType`; entity id = environment id). Absent file =
not declared (rows kept, `filePaths` empty); present = whole declaration. The variable /
state-variable / main-agent endpoints write through `gitwrite/DeclarationChangeService` (commit,
PR → `202` + `pendingPrUrl` with rows unchanged, gitless); a value-only variable edit is DB-only.
`environment_variables.type`/`description` (V13_1).

**Definition registry**: every per-type operation goes through one registry, never a switch/regex
ladder. Pure half: `platform-syncintegration` `com.platform.sync.definition.DefinitionKind` (+
`DefinitionKinds`): key, snapshot type, directory/file name/path pattern, `parse`, `toCanonicalMap`,
`refFields`, `secretLint`. Persistence half: `platform-application`
`com.platform.application.definition.DefinitionType` (+ `DefinitionTypeRegistry`,
`DefinitionRepositories`): `filePaths`, `deleteByFilePath`, `filePathOf`, `upsert`, `versionLines`,
`idsByPath`. Sync (webhook, resync and the gitless virtual repository, every provider), conflict
lookups, version ids and `GET /api/v1/definition-types` iterate it; fork/diff/merge need no per-type
hook (documents). `sync_conflicts.entity_type` for a gitless conflict is the kind's key. Adding a type = one `DefinitionKind` + one `DefinitionType`
(`DefinitionTypeRegistryTest` checks every hook is implemented).

**Skills** (docs/skills.md): `SkillDefinitionKind`, `ParsedSkill`, `SkillMarkdown`; multi-file writes
via `GitWriteService.proposeFiles`; index tables `skills` + `conversation_loaded_skills` (V12_4); REST
in `SkillService`/`SkillController`; runtime in `platform-langchain4j` `skills/` (`AgentSkills` on
`langchain4j-skills`, `SkillsPort` implemented by `SkillsPortImpl`), driven by `runtime.skills`
(`AgentSkillOptions`). Library slugs in `runtime.skills` are checked on save (400
`runtime.skills[i]`); one deleted later is skipped at runtime (span attribute
`platform.skills.missing`).

**Agent relations live in agent.yaml** (`tools:`, `knowledge_bases:`, `subagents:` slug-keyed maps,
`allow_human_handoff:`; shape in `YamlConfigFileParser`'s javadoc). `AgentRelationsService` is the
one DB ⇄ YAML converter: every agent write serializes the stored relations (never empty lists), the
grant/link/edge/handoff endpoints write through `AgentRelationsWriter.proposeAgentRelationsChange`
(commit or PR; a gitless project commits to its virtual repository), and a sync
reconciles the join tables from the file (`ConfigEntityUpsertService.upsertAll`: agents last,
relations re-reconciled once everything exists). The legacy list form still parses; an absent key or
a legacy *empty* list is "undeclared" and leaves the stored rows alone.

**One knowledge base per environment, created only explicitly.** `GET
/api/v1/environments/{envId}/knowledge-base` (`KnowledgeBaseQueryService.findForEnvironment`) is
read-only: the environment's KB (the oldest if legacy data holds several) or 200 with the JSON body
`null` (no KB yet is a normal state; `NullNode`, since Spring writes nothing for a null body). It
used to auto-provision one, so merely opening an environment page committed a kb.yaml; reads must
never create definitions. The only create is `POST .../knowledge-bases` (`proposeNewKnowledgeBase`,
400 when the environment already has one; picks an embedding-capable model config when none is
given). Tests: `KnowledgeBaseControllerTest`, `KnowledgeBaseQueryServiceTest`,
`VectorDatabaseAndRerankerIT.environmentKnowledgeBaseReadNeverCreatesOne`.

**kb.yaml**: `embedding_model:` is applied on sync (a change marks `needsReindex`; an unresolvable ref
keeps the current model). `sources:` is a structured list `[{type: url|git_file|upload, uri|name,
sha256?}]` reconciled into `kb_sources` by `KbSourceReconciler`; no sources is written `sources: {}`
(declared empty); legacy string lists and an empty list are undeclared. Deleting a KB removes kb.yaml
through the change path like any definition (`deleteKnowledgeBase`: 204 / PR 202 / stale 409). API source edits (`KbSourceService`) go through
`KnowledgeBaseSourcesWriter.proposeKnowledgeBaseSourcesChange`: kb.yaml first, rows only on a direct
commit (git or gitless), PR = pending marker only (202), stale =
409, duplicate source = 400 `uri`. An upload is its stored file name + the sha256 of its bytes
(= `kb_sources.checksum`); `KbUploadStorageService` keeps a content-addressed blob per project
(`<uploads>/blobs/<projectId>/<sha256>`) that a sync (git or gitless, incl. fork and merge) restores a missing
file from (`restoreFromBlob`). `UploadBlobGarbageCollector` deletes unreferenced blobs past a grace period (daily, `kb.uploads.blob-gc.*`; dry run `GET /api/v1/projects/{projectId}/upload-blobs/gc-report`); it reads every branch's kb.yaml through `GitRefs` (the virtual repo for gitless projects). Contract: docs/retrieval.md "Sources in kb.yaml, and uploaded files".

**Model configs are referenced by slug in git** (`model_configs.slug`, unique per project, V12_1,
backfilled from the model name): agent.yaml `model:`, kb.yaml `embedding_model:` and
`retrieval.llm_rerank_model:`, function steps' `modelConfig`. `ModelConfigRefs` converts at the git
boundary (write: id → slug; read: slug or legacy id → id); the database and the REST API keep ids
(an agent/KB API ref may also be a slug). Renaming a slug doesn't rewrite files that use the old one.
Agent runtime model refs (`runtime.guardrails.grounding.modelConfigId`,
`runtime.retrieval.queryTransform.modelConfig`, `runtime.retrieval.llmRerankModelConfigId`; listed
in `RuntimeOptionsInput.MODEL_REF_PATHS`) work the same way: a slug or id on save, stored as the id,
written as the slug in agent.yaml.

**A pull request never changes the served row** (protected environments): a change, delete or
relation edit proposed as a PR leaves every served field (and join row) as is and only records
`sync_status=DIRTY` + `pending_pr_url` (V12_2, on agents/tools/knowledge_bases/functions, exposed as
`pendingPrUrl`). The merge sync applies the content and clears the marker; a sync of unchanged
content (blob sha equal) keeps it. A *create* proposed as a PR still inserts its placeholder row
(nothing served to protect), marked pending.

**Protected environments** (`environments.protected`): set by an ADMIN via `PATCH
/api/v1/environments/{envId}` `{"isProtected": bool}` (`EnvironmentProtectionService`, audited
`environment.protection.changed`; the controller checks `orgAccess.atLeast("ADMIN")` itself because
the same PATCH's `mainAgentId` stays a MEMBER operation). `GitRefs.protectedWrites` is the one gate
every UI write asks (`DefinitionWriteService`, `SkillService`, `DeclarationChangeService`): git
project → PR; **gitless project → `ProtectedEnvironmentException` (409 `ENVIRONMENT_PROTECTED`)**,
since the virtual repository has no PRs: a protected gitless environment only changes by a merge
(`GitlessMergeService` writes documents itself and never asks the gate; fork/resync neither). Call
it inside the try that rolls back a placeholder row, like any write failure (docs/gitless.md
"Protected environments").

**A fork never copies secret values** (`EnvironmentForkService.copyEnvironmentSettings`): a secret
variable is declared in the fork (same key, still secret) with no value, listed with
`needsValue: true` (UI tag "needs value") until set. Plain variables, state declarations and
(disabled) webhooks are copied.

Definition creation flow (agents, tools, knowledge bases, functions — `DefinitionWriteService.create`,
called by `AgentDefinitionWriter.proposeNewAgent`, `ToolDefinitionWriter.proposeNewTool`, …):
insert a `DIRTY`-status placeholder row first (so the DB — not the git write — is the source of the
generated id and the slug-uniqueness check), write the YAML file with `baseBlobSha=null` (the same
signal `GitWriteService.proposeChange` treats as "must not exist yet"), roll back the row on any
failure (`StaleBase` result **or** a thrown exception — both paths, handled in one place).

**Where the UI write path lives** (`gitwrite/`): `GitChangeProposalService` is a thin facade (same
public methods and input records every caller uses) over one writer per definition type —
`AgentDefinitionWriter`, `ToolDefinitionWriter`, `KnowledgeBaseDefinitionWriter`,
`FunctionDefinitionWriter` — plus `AgentRelationsWriter` (relation edits), `KnowledgeBaseSourcesWriter`
(source edits) and `MainAgentProvisioner` (`getOrCreateMainAgent`). All of them write through
`DefinitionWriteService`: `GitRefs` target + protected gate, compare-and-swap via `GitWriteService`,
commit vs PR, the pending marker, placeholder rollback, audit, stale-base conflicts. Git and gitless
share it; the only difference left is that a gitless stale base (change or delete, every type) is not
recorded as a sync conflict — it is just the 409 `STALE_BASE` response and the editor reloads.

## Git providers (`GitProviderPort`) and push webhooks

The "UI edit → git commit/PR" path (`GitChangeProposalService` → per-type writer →
`DefinitionWriteService` → `GitWriteService`) is
provider-neutral. `com.platform.sync.git` (in `platform-syncintegration`) defines `GitProviderPort`
(get file, direct write, create branch, commit to branch, open change request, compare refs,
ensure push webhook); its DTOs are plain records, no SDK types. Adapters: `GitHubProviderAdapter`
(`platform-github-sync`, GitHub App auth), `GiteaProviderAdapter` (`platform-gitea-sync`,
live-tested against the compose Gitea: `GiteaProviderAdapterLiveIT`, `GitWriteServiceGiteaLiveIT`),
`GitLabProviderAdapter` (`platform-gitlab-sync`, REST v4, unit-tested only; see its `CLAUDE.md`).

- `GitWriteService` (`platform-syncintegration`, `com.platform.sync.write`) does the
  per-file compare-and-swap via `getFileContent` before writing, then either `writeFileDirect` or
  branch + commit + change request for protected environments. It picks the adapter via
  `GitProviderRegistry.forProvider(GitRef.provider())`. The registry is built from every
  `GitProviderPort` bean; a new provider = an adapter module as a `platform-application`
  dependency + a `@Bean` method.
- **Per-project provider**: `projects.git_provider` (`GITHUB|GITLAB|GITEA`). The repo columns stay
  named `github_repo_owner`/`github_repo_name`/`github_installation_id` for every provider, because
  they are the literal JSON keys of the public REST contract (`ProjectSummary`,
  `CreateProjectRequest`). `github_installation_id` only means something for GitHub; GitLab and
  Gitea use one global bot credential per provider from `application.yml` (a deliberate
  self-hosted scope limitation).
- **Config**: `gitlab.base-url`/`GITLAB_BASE_URL` (default `https://gitlab.com`),
  `gitlab.token`/`GITLAB_TOKEN`; `gitea.base-url`/`GITEA_BASE_URL` (default
  `http://localhost:23001` for a host run; compose overrides it with `http://gitea:3000`),
  `gitea.username`/`password` = the same `GITEA_ADMIN_*` vars `gitea-init` seeds with.
  **Pointing a project at the seeded local Gitea for testing**: create a project with `gitProvider: "GITEA"`,
  `githubRepoOwner: "platform-bot"`, `githubRepoName: "test-repo"`.
- **Browser-facing host URLs**: `ProjectSummary` carries `gitRepoBaseUrl` (`<host>/<owner>/<name>`)
  and `gitHostBaseUrl` (`GitHostUrls`, null when gitless) so the UI recognises links to a
  self-hosted host. From `github.web-url` (`GITHUB_WEB_URL`, default `https://github.com`),
  `gitlab.web-url` (`GITLAB_WEB_URL`, default `gitlab.base-url`) and `gitea.web-url`
  (`GITEA_WEB_URL`, default `gitea.base-url`; compose sets the public `http://localhost:23001`
  because the backend's `GITEA_BASE_URL` is the internal `http://gitea:3000`).
- **Push webhooks, all three providers**: `POST /webhooks/github|gitea|gitlab`
  (`GitHubWebhookController`; `GitProviderWebhookController` + `GitWebhookSecretVerifier` +
  `ProviderPushPayloads`) feed `BranchSyncCoordinator` → environment lookup by provider + repo +
  branch → `GitSyncEventHandler` (reads files through the port at the push sha; which files matter
  and how they're applied comes from the definition registry, so every type syncs on every provider,
  skills included: a `SKILL.md` or `references/*.md` change re-syncs that skill). Changed files come
  from the payload or `compareRefs`; when they can't be determined (truncated GitLab payload) a full
  `EnvironmentResyncService` resync runs instead. The first push of a brand-new branch (`before`
  all zeros, or GitHub's `created: true`) also gets a full resync of the environment mapped to that
  provider + repo + branch (nothing to diff against); a new branch no environment maps to is
  ignored (debug log). Gitea/GitLab hooks are auto-registered on project
  create (`gitprovider/GitWebhookRegistrationService`, idempotent by URL, best effort) with a per-project
  secret (`projects.git_webhook_secret`, AES-GCM) at `PLATFORM_GIT_WEBHOOK_BASE_URL`
  (host-run default `http://host.docker.internal:28080`), re-ensured for every existing Gitea/GitLab
  project on startup (`gitprovider/GitWebhookStartupRegistrar`, daemon thread after `ApplicationReadyEvent`,
  non-fatal; off via `platform.git-webhooks.register-on-startup` /
  `PLATFORM_GIT_WEBHOOK_REGISTER_ON_STARTUP=false`, and the Gradle test task turns it off), and on
  demand via `POST /api/v1/projects/{projectId}/git-webhook` (ADMIN; `{registered, url, message}`,
  400 for GitHub/gitless; the project overview's "Re-register webhook" button). Security chain:
  `infra/CLAUDE.md` "Git push webhooks".
- Creating a repo-backed environment (fork or existing branch) queues a SYSTEM resync after commit
  (`sync/EnvironmentResyncTrigger`). The merge engine's no-PR atomic merge is still GitHub-only.

## API docs

`GET /v3/api-docs` (springdoc, derived from the real controllers), Swagger UI at
`/swagger-ui.html`, and a Scalar reference titled "Runtime API Reference" at `GET /docs`
(`ApiReferenceController`; never call it "Voiceflow API"). `OpenApiSnapshotExportIT` (runs only
with `OPENAPI_SNAPSHOT_OUT=<file>`) dumps the spec; frontend-next's `bun run api:sync` /
`api:check` drive it to keep the generated TS types in sync.

## Voiceflow-compatible runtime

### Voiceflow-compatible interact endpoint (V3, `POST /state/user/{userId}/interact`)

Drop-in for Voiceflow's general-runtime Dialog Manager API (`request`/bare trace array shape, not
the newer `/v1/stable/conversation` API). Code: `compat/VoiceflowCompatService` (class javadoc has
the rationale), `VoiceflowCompatConversationController`.
- Auth: `Authorization: <raw runtime API key>`, no `Bearer`. The project comes from the key
  (`RuntimeApiKeyPrincipal.projectId()`); there is no `projectID` in the contract.
- Environment: `versionID` header matched against `Environment.branchName`; omitted → the
  project's default environment (via traffic split), not Voiceflow's "production".
- Agent: the environment's main agent (`EnvironmentEntity.mainAgentId`), lazily created for legacy
  environments (`MainAgentProvisioner.getOrCreateMainAgent`). Optional non-Voiceflow `agentId`
  query parameter.
- Conversation: found-or-created per `(agentId, userId)`, run through
  `ChatExecutionService.startConversation`/`streamTurn` collected synchronously.
- `state.variables` seeds a new conversation's state (over declared defaults) or merges into the
  existing one; same validation as the native start (400 `field: state.variables[.key]`), run
  before any conversation is created.
- Only `launch` and `text`; other request types → 400. Emits `text`/`debug`/`end` traces only. A
  `launch` that creates the conversation returns its `conversation.started` function messages as
  `text` traces (docs/functions.md "Conversation hooks"), else an empty trace array.

### V4 session runtime (`/v4/sessions`, `/v4/interact`)

Code: `platform-application` `com.platform.application.runtime`, `platform-api`
`RuntimeV4Controller` + `security/RuntimeSessionAuthenticationFilter`. Schema
`V8_1__runtime_sessions.sql`. Contract and action mapping: `docs/voiceflow-v4-compat.md`.
- Session key = `vf_sess_` + 32 SecureRandom bytes base62; only the SHA-256 is stored. One live
  session per (project, env, userID) (partial unique index); a new one ends the old as `replaced`.
  Sliding expiry (`platform.runtime.session.ttl` 24h, `.inactivity-timeout` 30m); expired/ended → 404.
- **Ending is always an atomic `UPDATE … WHERE ended_at IS NULL [RETURNING]`**, so exactly one
  instance runs the side effects (conversation `ENDED`, files expired, `runtime.session.end` +
  `conversation.ended` webhooks). The `@Scheduled` sweeper claims rows with `FOR UPDATE SKIP LOCKED`;
  `platform.runtime.session.sweeper-enabled=false` turns it off (ITs do).
- `versionID` = `"v_"` + 24 hex of SHA-256 over the env's definitions of every registered type
  (`DefinitionType#versionLines`: `id:source_blob_sha`, the file's blob sha for git and gitless alike) + the main
  agent id.
- Interact = `prepare` then `ChatExecutionService.streamTurn(conversationId, text, TurnExtras)` —
  the native chat path, so tools, delegation, KBs, secret redaction, webhooks and tracing are
  identical. `debug` traces only with `?debug=true` / `config.debug`.
- CORS: `/v4/**` allows any origin without credentials. SSE is a raw `ResponseBodyEmitter`
  (`event: trace` frames, final `event: end`); a client disconnect is logged at debug.
- Attachments: extracted file text goes into `metadata.modelInput` on the user message (memory keeps
  it), images as `ImageContent` (LangChain4j 1.20.0 only takes contents from a
  `@UserMessage`-annotated parameter). External URLs only via `RuntimeFileUrlPolicy` +
  `PinnedHttpFetcher.getBytes`.

### V4 Socket.IO (`platform-api` `com.platform.api.socket`)

`RuntimeSocketServer` (`SmartLifecycle`, netty-socketio) on `platform.runtime.socket.port`, path
`/v4/interact/socket`; same `RuntimeInteractService.prepare` + `stream` as SSE. Each socket has a
serial task queue on virtual threads (no overlapping turns). `session.ended` and handoff pushes are
in-process events, so **a single instance or sticky sessions are required**. The Gradle test task
sets `platform.runtime.socket.port=0` so cached IT contexts don't collide.

## Human handoff (`com.platform.application.handoff`)

Voiceflow-style custom handoff service. Schema `V8_2__handoff.sql` (**frozen, deployed**; changes go
in new migrations). Wire contract: `docs/voiceflow-v4-compat.md` "Status of part 2".
- `HumanHandoffService` is the real `HandoffPort` (`@Primary` over `UnconfiguredHandoffPort`). A
  live handoff (REQUESTED/ACTIVE, one per conversation by partial unique index) sets
  `conversations.status = HANDED_OVER`; while live the AI does not answer and user input is relayed
  (`relayUserInput` persists the message itself). After it ends, human-agent messages feed the AI's
  memory as `[<name> (human agent)]: …`.
- Outbound `CustomHandoffClient`: Apache HttpClient 5 with `HandoffUrlPolicy` as its DNS resolver
  (pinned, no redirects), timeout + retries on 429/5xx/IO only, stable idempotency keys
  (`HandoffOutboundDispatcher.idempotencyKey`). **HTTP calls run outside DB transactions.**
- Layout: `HumanHandoffService` keeps the entry points (start/relay/actions/return to AI/views);
  `HandoffOutboundDispatcher` makes every outbound call, `HandoffRequestBuilder` builds the create
  body (transcript, summary), `HandoffTransitions` applies joined/agent message/file/ended (inbound
  webhook and user-side end), `HandoffRecorder` does status flips, notices, timeline events, live
  bus and spans. None of them is `@Transactional`.
- Inbound `POST /handoff/webhook/custom` (`HandoffInboundWebhookService`, own `@Order(-10)` chain):
  `Bearer <inbound secret>` or Voiceflow's `X-Signature` HMAC (±300 s). Secrets are AES-GCM
  encrypted (not hashed) so HMAC can be verified, and shown once. The whole batch is validated
  before anything is applied; dedupe by `(integration_id, event_id)`, deleted again on a failed
  apply so retries work.
- Live bus `HandoffEventPublisher` (default in-process, single node). Consumers:
  `GET /api/v1/conversations/{id}/handoff/stream` and the Socket.IO server.
- Triggers: V4 `live-agent-handoff`, `POST /api/v1/conversations/{id}/handoff`, and the built-in
  `request_human_handoff` tool (only on top-level turns of agents with `allow_human_handoff`, when
  the project has an enabled integration). Handoff settings are Postgres-only like grants.
- Integrations API `/api/v1/projects/{projectId}/handoff-integrations` (MEMBER read; ADMIN write,
  rotate-secret, test). At most one enabled integration per project.
- Tracing: `HandoffTracing` CHAIN spans `handoff.start|relay|end|inbound`.

## Initial conversation state & the state API

`chat/ConversationStateService` (validation + read/merge), `ConversationController`.
- **Start** (`POST …/agents/{agentId}/conversations`, `POST …/environments/{envId}/conversations`):
  optional `{"state": {...}}`; merge order declared defaults < request `state`; `null` suppresses a
  default. Each seeded key is a `STATE_UPDATE` trace with `source: default|initial`.
- **Validation** (400 `{errorCode, message, field}`), before the conversation row exists: object;
  keys `[a-zA-Z_][a-zA-Z0-9_]*` ≤ 128 chars; declared keys must match their type; undeclared keys
  accepted; ≤ 100 keys and 64 KB per request. Reserved clock keys are rejected for every writer
  except conversation creation.
- `GET`/`PATCH /api/v1/conversations/{id}/state` (merge, `null` removes). Writes go through
  `ToolVariablesPortImpl.save/deleteConversationState` — the same path as a JS tool's `state.set` —
  so every change is a `STATE_UPDATE` row with an `actor` plus one `conversation.state.update` audit row.
- **Runtime transcript state API** `/state/transcript/{transcriptId}` (`compat/TranscriptStateService`,
  runtime API key, transcriptId = conversation id): `GET`, `PUT` (replace), `PATCH …/variables`
  (merge), `DELETE` (**reset to declared defaults**, not empty). Another project's / unknown /
  malformed id → the same 404. Writes to a non-`ACTIVE` conversation → 409 `CONVERSATION_ENDED`.
- **Schema detection** (`state/StateShapeObservationService`): validated payloads are observed off
  the request path (one daemon thread, bounded queue, drops when full;
  `platform.state.schema-detection.async=false` runs inline). Keys containing
  `token|key|secret|password|auth|email` keep no examples. Suggestions API
  `GET …/state-variables/suggestions` (MEMBER), `…/{key}/declare` and `…/{key}/dismiss` (ADMIN).
  Declaring sets **no default value unless given** (a typed zero default would defeat
  `| default:` filters).

## System variables & the replay clock (docs/system-variables.md)

- **Inject `ConversationClock`; never call `Instant.now()`** for anything the model, tools or
  functions see. `system.*` is computed on every read (`SystemVariablesService.compute`) and never
  stored in `conversation_state`.
- The clock pin (`conversations.clock_override`, `clock_frozen`) is set only at creation (native
  `clockOverride`/`clockFrozen`, V3/V4 reserved `__clock_override`/`__clock_frozen` variables).
- `system.turn` counts user messages minus handoff-relayed ones, never trace rows, so hops and
  delegations don't inflate it.

## Functions (`com.platform.application.function`, docs/functions.md)

Deterministic step pipelines run on transcripts (lifecycle events or manual runs).
- Git-backed like tools (`ParsedFunction`, `functions` index table, fork/gitless merge, semantic
  diff, resync, version id); writes via `FunctionDefinitionWriter` (`GitChangeProposalService.proposeNewFunction/…`).
- Saves need a passing draft test (`TestRunRegistry`, `ConnectionType.FUNCTION`).
- **YAML gotcha**: SnakeYAML reads `on:` as boolean `true`; `YamlConfigFileParser.yaml11BooleanKeys`
  maps boolean keys back to strings.
- `FunctionRunner` uses its own bounded pool and is **not a Spring bean** (an Executor bean would
  displace Boot's task executor/scheduler). RUNNING runs are marked FAILED at startup.
- Lifecycle runs are dispatched AFTER_COMMIT and made idempotent by the partial unique index
  `uq_function_runs_lifecycle` (`INSERT … ON CONFLICT DO NOTHING`).
- **Synchronous hooks** (`FunctionHookService`, both fail open): `conversation.started` (end of
  `ChatExecutionService.startConversation`, i.e. `ConversationStarter`; outputs → assistant
  messages `metadata.source=function`, returned by native start `openingMessages`, V3 launch and V4
  launch) and `turn.started` (first hop of each turn in `HopLoopRunner`, after the user message is saved; one shared timeout
  `platform.functions.turn-started-timeout`; `{variables}` merged into state; excluded from the
  idempotency index by `V12_6`). IT: `FunctionHooksIT`.

## Agent routing & runtime options (docs/agent-routing.md)

- Edges have `mode` `DELEGATE|TRANSFER`. TRANSFER tools (`transfer_to_<slug>`, `return_to_caller`)
  exist on top-level hops only; the active agent stack lives in `conversations.active_agent_stack`.
- `chat/HopLoopRunner` runs the hop loop, `chat/routing/AgentRouter` (pure) decides;
  cap `platform.chat.max-agent-hops`. When the cap stops a transfer/return it emits a
  `hop_cap_reached` event (SSE `hop_cap_reached`); if no hop produced text the reply is
  `runtime.routing.hopCapFallbackMessage`.
- System prompts: `platform-langchain4j` `prompt/SystemPromptComposer` (fixed order).
- `runtime:` options (`AgentRuntimeOptions`, a registry of sections: `skills`, `guardrails`,
  `retrieval`, `routing`, ...): validate at write boundaries with `RuntimeOptionsInput` (400
  `field: runtime.<path>`), read leniently; unknown keys rejected. `runtime.retrieval` = agent-level
  KB retrieval (contextual query rewrite, `minRelevance`/`weakHitThreshold`, LLM re-ranker).
- **Reply checks** (`runtime.guardrails`, docs/reply-guardrails.md): `platform-langchain4j`
  `guardrail/` (`ReplyCheckOutputGuardrail` = mechanical rules + LLM grounding verifier + corrective
  re-prompt, fails open; `DraftSafeTokenStream` = only approved text streams, also for agents
  without checks, since LangChain4j replays the buffered draft after output guardrails). `GUARDRAIL`
  trace rows → timeline `reply_check`; verifier model via `ProjectGuardrailVerifierModelResolver`
  (project utility model by default).
- `end_conversation` (reserved state key) ends the conversation after the reply
  (`TurnPersistence.honourEndConversation`).
- **Chat runtime layout** (`com.platform.application.chat`): `ChatExecutionService` is a thin
  facade (public API used by controllers, V3/V4 runtimes, socket server) over `ConversationStarter`
  (creation, state seeding, `conversation.started`), `HopLoopRunner` (turn + hop loop),
  `TurnStreamObserver` (one hop's `TokenStream` → SSE events), `TurnContextAssembler`
  (`AssemblyRequest`, memory, KB retrievers, draft assembly) and `TurnPersistence` (messages,
  traces, turn state). Optional beans are `ObjectProvider` constructor params; unit tests build the
  graph with `ChatTestFixture`.

## Runtime API keys (`runtime_api_keys`)

Customer-facing credentials for `/state/user/**`, `/state/transcript/**` and `/v4/sessions/**`.
Distinct from `api_keys` (outbound provider keys, reversibly AES-encrypted): a runtime key is only
ever verified, so it's **one-way hashed** (SHA-256). Format `rtk_live_<32 url-safe chars>`, shown
once at creation (`POST /api/v1/projects/{projectId}/runtime-api-keys`); only `key_prefix` (12
chars) and `key_hash` are stored. `DELETE …/{keyId}` revokes irreversibly. Managed in the UI on the
project's Integrations page.
- `last_used_at` (returned as `lastUsedAt`, null = never used): every runtime-key check goes through
  `RuntimeApiKeyService.authenticate`, which calls `RuntimeApiKeyUsageTracker.recordUse` on a match.
  Throttled to one write per key per minute (in-memory per-key cache + a conditional `UPDATE … WHERE
  last_used_at IS NULL OR last_used_at < now - 1 min`, which also holds across instances); failures
  are logged, never thrown into auth.

## Local dev without Docker rebuilds

Don't rebuild the backend image to test a change. Run it on the host JVM against the rest of the
stack:

```
docker compose stop backend                      # if the container was up (port 28080 clash)
docker compose up -d postgres gitea gitea-init
backend/scripts/dev-run.sh                       # binds localhost:28080
```

Whichever process is bound to `localhost:28080` answers; there's no gateway. `dev-run.sh` sources
`infra/.env` (real `POSTGRES_PASSWORD`) and activates the `local` profile (`application-local.yml`,
enables `DevOrgSeeder`: `dev`/`dev`, OWNER of `acme-dev`). It works because compose publishes
Postgres (`25432`) and Gitea (`23001`) to the host. `dev-run.sh` doesn't read
`infra/observability.env`; export `PLATFORM_OBSERVABILITY_EXPORTERS_0_*` in your shell to trace.
`spring-boot-devtools` (`developmentOnly`) restarts the app on recompile
(`./gradlew :platform-bootstrap:classes`) — but it reloads classes, not resources, so a migration
change needs a real restart (see "Known gotchas").

**Never write a self-referential placeholder** (`FOO: ${FOO:default}`) in `application.yml`: a host
run without that env var hits Spring 6.2's "Circular placeholder reference". Use a plain default;
property binding already checks OS env vars first (relaxed binding: `platform.chat.max-agent-hops`
← `PLATFORM_CHAT_MAX_AGENT_HOPS`).

## Configuration

Application code reads configuration only through typed, `@Validated` `@ConfigurationProperties`
records — **no `@Value`** (main sources have none). The record holds the defaults (`@DefaultValue`,
or the compact constructor for blank-string / derived defaults); `platform-bootstrap`'s
`application.yml` mirrors them with the same keys and env-var placeholders as before, and
`ConfigurationPropertiesDefaultsTest` (platform-bootstrap) fails when a record default, the YAML and
its documented value drift apart. Records are registered by `@ConfigurationPropertiesScan` on
`Application`; consumers take the record as a constructor parameter. Constraints only reject values
that could never start (e.g. socket port outside 0–65535, a null duration the constructor calls
`toMillis()` on); clamps such as hop cap ≥ 1 stay in the consumers. A new setting = a component on
the area's record + the YAML entry + the expected value in that test. Unit tests use the canonical
constructor or `TestProperties.defaults/bind` (platform-application test sources).

| Record (module, package) | Prefix | Keys |
|---|---|---|
| `PlatformProperties` (application, `config`) | `platform` | `public-base-url` |
| `AuthProperties` | `platform.auth` | `lockout.max-failures`, `lockout.duration` |
| `ChatProperties` | `platform.chat` | `max-agent-hops`, `hop-cap-fallback-message` |
| `TranslationProperties` | `platform.translation` | `timeout` |
| `SystemVariablesProperties` | `platform.system-variables` | `default-timezone` |
| `GitlessProperties` | `platform.gitless` | `backfill-on-startup` |
| `WebhookProperties` | `platform.webhooks` | `allow-private-targets` |
| `KnowledgeProperties` | `platform.knowledge` | `allow-private-sources` |
| `KbUploadsProperties` | `kb.uploads` | `dir`, `blob-gc.enabled`, `blob-gc.grace-period` |
| `HandoffProperties` | `platform.handoff` | `allow-private-targets`, `request-timeout`, `max-retries`, `retry-initial-delay`, `transcript-turns` |
| `RuntimeProperties` | `platform.runtime` | `session.ttl`, `session.inactivity-timeout`, `files.{dir,max-bytes,max-per-turn,ttl,allow-private-urls,max-extracted-chars}` |
| `FunctionsProperties` | `platform.functions` | `max-steps`, `run-timeout`, `max-transcript-chars`, `wait-timeout`, `workers`, `queue-capacity`, `expression-timeout`, `expression-max-depth`, `webhook-timeout`, `webhook-max-response-bytes`, `turn-started-timeout`, `conversation-started-timeout` |
| `StateProperties` | `platform.state` | `schema-detection.{enabled,async,min-occurrences}` |
| `GitHubProperties` | `github` | `web-url`, `template.owner`, `template.repo` |
| `GitLabProperties` | `gitlab` | `base-url`, `token`, `web-url` (default: `base-url`), `webhook-secret` |
| `GiteaProperties` | `gitea` | `base-url`, `username`, `password`, `web-url` (default: `base-url`), `webhook-secret` |
| `GitWebhooksProperties` | `platform.git-webhooks` | `callback-base-url` (`PLATFORM_GIT_WEBHOOK_BASE_URL`), `register-on-startup` |
| `RuntimeSocketProperties` (api, `socket`) | `platform.runtime.socket` | `host`, `port`, `path`, `allowed-origin`, `max-message-bytes`, `rate-limit-per-second`, `idle-timeout`, `start-timeout`, `shutdown-grace` |
| `ObservabilityProperties` (langchain4j, `observability.export`; JavaBean) | `platform.observability` | `capture-content`, `allow-private-targets`, `service-name`, `project-name`, `cache-ttl`, `exporters[n].*` |

Still annotation placeholders (framework attributes, not injection): `@Scheduled`
`platform.runtime.session.sweep-interval` (`RuntimeSessionSweeper`) and `kb.uploads.blob-gc.cron`
(`UploadBlobGarbageCollector`); `@ConditionalOnProperty` `platform.runtime.socket.enabled`,
`platform.runtime.session.sweeper-enabled`, `platform.dev-seed.enabled`. `AesGcmCipher` reads
`API_KEY_ENCRYPTION_SECRET` from the process environment directly. `hibernate-validator`
(`spring-boot-starter-validation`) is on the classpath for these records only, so JPA's own Bean
Validation is off (`spring.jpa.properties.jakarta.persistence.validation.mode: none`).

## LangChain4j (`platform-langchain4j`)

Pinned to `1.20.0` (`langchain4j` in `gradle/libs.versions.toml`; `langchain4j-skills` is
`libs.langchain4j.skills`). `AgentAssembler` builds a
per-turn `AiServices` instance: granted tools + subagent tools (`ToolAccessGuard`-gated), a
`RetrievalAugmentor` when KBs are linked, `SecretLeakageOutputGuardrail` (redacts credential-shaped
substrings from the response, also on streamed tokens), and observability listeners. Tool kinds:
`HTTP`, `MCP_SERVER`, `JAVA_BEAN`, `LANGCHAIN4J_BUILTIN`, `JAVASCRIPT` (GraalVM sandbox); variable
namespaces `input`/`state`/`vars`/`system`; `POST /api/v1/tools/test-run` runs an unsaved draft. Full
design: `platform-langchain4j/CLAUDE.md`.

- **Tool errors never reach the model raw**: `ToolExecutionErrors.sanitize(...)` logs the exception
  and returns a generic categorized message; `DelegatingSubagentTool` returns
  `"Error: delegation to subagent '<slug>' failed."`.
- **Provider coverage** (`ChatModelFactoryImpl`): `OPENAI`, `OLLAMA`, `OPENAI_COMPATIBLE` and `AZURE_OPENAI` share one
  `OpenAiChatModel` builder path (Azure via `customHeaders` `api-key` + `customQueryParams`
  `api-version`, deployment path in `baseUrl`; no Azure SDK). `ANTHROPIC` and `BEDROCK` have their
  own paths; a legacy `BEDROCK` `api_keys` value is a JSON blob
  (`{"accessKeyId","secretAccessKey","region"}`) parsed in `ChatModelFactoryImpl`. More providers
  come through model connections (below).
- Not adopted: `langchain4j-spring-boot-starter` (static models; ours load per request),
  `langchain4j-agentic`, streaming cancellation (unsupported in 1.20.0).

**Observability**: chat models carry `TracingChatModelListener`; `AiServices` instances register
`AgentInvocation*Listener`s and wrap tool executors in `ToolSpanDecorator`; retrieval, embedding
and re-ranking are wrapped too. OpenTelemetry spans with **OpenInference** attributes
(`com.platform.langchain4j.observability`): one trace per chat turn, root `AGENT` → `LLM` / `TOOL`
/ nested `AGENT` / `RETRIEVER` → `RERANKER` / `EMBEDDING`, `session.id` = conversation id. No trace
backend is bundled; spans go over OTLP to:
- global exporters `platform.observability.exporters[n]` (in Docker: `infra/observability.env`);
- per-project destinations (`observability_destinations`,
  `/api/v1/projects/{projectId}/observability-destinations`, MEMBER read / ADMIN write), routed by
  `platform.project_id` on the root span (and optionally `platform.environment_id`); header values
  AES-GCM encrypted and never returned; endpoints go through the outbound URL policy. Create needs a
  passing draft test (`TestRunRegistry`); update only when the tested hash changes.
  `ObservabilityPresetFields` builds vendor headers from each preset's fields and recovers secrets
  from the stored headers: secrets live only in the encrypted headers, `settings` holds non-secret
  values.

`OBSERVABILITY_CAPTURE_CONTENT=false` drops all bodies. Nothing configured → nothing is sampled.
Secrets are redacted from every exported attribute (`SecretRedactor`, `ToolSecretParamRegistry`).
Config contract: SETUP.md "Observability (OpenTelemetry / OpenInference)".

## Language-model connections (`model_connections`, docs/integrations-contract.md §1)

Code: `com.platform.application.modelconnection`, `ModelConnectionController`, `V4__model_connections.sql`.
`ModelConnectionService` is the transactional facade (CRUD, audit); its collaborators run inside its
transactions: `ModelConnectionValidator` (payload rules, test hash), `ModelConnectionDiscovery`
(credential resolution, verify/discover), `ModelConnectionMaterializer` (connection/env/model rows),
`ModelConnectionRoles` (project defaults), `ModelConnectionViews` (read model).
- A connection is a project-scoped provider account; its enabled models are ordinary
  `model_configs` rows, so agents and KBs still reference `modelConfigId`. Saving materializes
  connection settings (limits, retries, fallback, `params.promptCache` only while on) onto those
  rows, so `ModelFallbackRetryExecutor` does retry-then-fallback with no new engine.
- **Keys go through `ModelCredentialResolver` only** (chat, fallback, KB ingest, retrieval,
  test-query). Order: connection disabled in the env → `ModelUnavailableException` (= try fallback);
  `credentialRef` per environment; the connection's `legacy_api_key_id`; the row's own `api_key_id`.
- Migration V4 wrapped each existing project-scoped config into a connection; wrapped connections
  stay on their legacy `api_keys` key until edited with a `credentialRef`, `api_keys` rows are never
  copied or deleted, and platform-wide configs aren't wrapped.
- Saves require a passing `ModelConnectionDraftTester` run (409 `test_required`); it uses the
  agent's real assembly with the unsaved model (`buildDraftAssemblyRequest`), and tools execute live.
- Prompt caching (docs/prompt-caching.md): off = byte-identical requests; keep it that way.
- Model discovery: `discovery/ModelDiscoveryClientImpl`. Jlama was not added (needs incubator
  vector flags and runs CPU inference inside the API process).

## Vector databases & rerankers (docs/integrations-contract.md §2–§4, docs/retrieval.md)

Shared pieces in `com.platform.application.connections` (`CredentialRefResolver`,
`TestRunRegistry`, `ConnectionsCatalog`, `ConnectionsService`). Schema `V3__integrations.sql` is
frozen, deployed: changes go in a new migration.
- Credentials are `credentialRef: "secrets.KEY"` environment secrets, resolved per environment at
  use time; nothing is stored on the connection.
- `TestRunRegistry`: in memory, 15-minute TTL, keyed by payload hash; saving without a passing run →
  409 `test_required`.
- Runtime: `EmbeddingStoreFactoryImpl` (built-in `PgVectorEmbeddingStore` + one `VectorStoreAdapter`
  per provider) and `ScoringModelFactoryImpl` (one `ScoringAdapter` per reranker). New provider =
  adapter + catalog entry + fields. `ClientSideFilteringEmbeddingStore` wraps stores that ignore
  search filters (Weaviate 1.20.0-beta30 and Vespa ignore them).
- `KnowledgeRetrievalService` is the single place that builds a KB's store, effective settings
  (`RetrievalSettingsResolver`: agent override → KB → reranker defaults → defaults) and retriever.
  An external collection is shared per environment and filtered on `knowledgeBaseId`; the built-in
  store keeps one table per KB. Changing `vector_database_id` sets `needs_reindex`.
- **Vector removal** goes through one routine (`knowledge/KbVectorRemoval`, after commit): native
  `removeAll(Filter)`, else remove by ids from a filtered search, else mark `needsReindex`. Every
  retriever is also wrapped in `liveSourcesOnly`, dropping matches whose source no longer exists.
- kb.yaml `vector_database:` / `retrieval:` are only emitted when set, so existing files stay
  byte-identical (`KnowledgeBaseYamlRoundTripTest`).
- Hybrid retrieval, relevance floors, weak-hit and the LLM re-ranker are all opt-in
  (docs/retrieval.md); hybrid keyword search needs Postgres (built-in or external pgvector).
- **Spring Boot friction**: the adapters pull Cassandra/MongoDB/Elasticsearch/Couchbase drivers onto
  the classpath, so `application.yml` excludes their auto-configurations and health indicators.
  Keep that list in sync when adding a driver-backed adapter.
- The boot jar is ~570 MB, mostly vector-store modules (onnx-scoring and vertex-ai are the largest).
  Dropping a provider = remove its dependency, adapter and catalog entry (flip to COMING_SOON).
- Local test servers: `infra/CLAUDE.md` "Integrations profile".

## Outbound URL policy (SSRF) and KB source containment

- **Any server-side fetch of a user-supplied URL goes through `outbound/OutboundUrlPolicy`**
  (`platform-application`). Subclasses carry the flag, field and wording: `WebhookUrlPolicy`
  (`platform.webhooks.allow-private-targets`, field `url`), `knowledge/KnowledgeSourceUrlPolicy`
  (`PLATFORM_KNOWLEDGE_ALLOW_PRIVATE_SOURCES`, field `uri`), `HandoffUrlPolicy`
  (`PLATFORM_HANDOFF_ALLOW_PRIVATE_TARGETS`), all default `false`. Rules: http(s) only, no
  credentials in the URL, every resolved address checked. Metadata/link-local/unspecified/multicast
  are always blocked; loopback, RFC 1918, CGNAT and ULA (where Docker service names resolve) are
  blocked unless the flag is on. `validateForSave` runs on create/update (400 + field); at fetch
  time `PinnedHttpFetcher` (Apache HttpClient 5, the policy as its `DnsResolver`, so it's
  DNS-rebinding safe) follows redirects by hand, re-checking every hop. A new user-URL fetcher
  should use those two, not a raw `HttpClient`.
- **Admin-configured endpoints** (model-connection base URLs/discovery, vector database and reranker
  URLs, the pgvector JDBC URL) legitimately target private hosts. They only call
  `OutboundUrlPolicy.rejectCloudMetadataTarget`. HTTP *tools* are deliberately unrestricted
  (admin-authored).
- **`UPLOADED_OBJECT` KB sources are upload-only.** `KbSourceService.create/update` reject that
  type (and editing an uploaded source). Every read or copy of an upload resolves the path through
  `KbUploadStorageService.resolveStoredFile` (normalize + `toRealPath` + must be under the uploads
  root). `GIT_FILE` uris must pass `KbSourceService.requireRepoRelativePath`.

## Known gotchas

- **Constructor injection only.** No `@Autowired` setters or fields (and no `@Lazy` setters): every
  collaborator is a constructor parameter, and a class with one constructor carries no annotation.
  An optional bean (or one that would close a cycle) is an `ObjectProvider<T>` parameter resolved
  at the point of use with `getIfAvailable()` (null = absent, same as the old `required = false`
  setter); a list of optional beans is `ObjectProvider<T>.orderedStream()`. `@Autowired` stays only
  on the production constructor of a class that also has a package-private/test seam constructor
  (a `Clock`, `HostResolver`, HTTP client, sleeper). Unit tests pass `TestProviders.empty()` /
  `of(bean)` / `settable()` (`platform-application` and `platform-langchain4j` test sources). Code
  uses imports, not inline fully qualified names (javadoc links excepted; keep an FQCN only for a
  real simple-name clash). Records keep their canonical constructor plus only the conveniences main
  code calls; tests use the canonical one.

- **`server.forward-headers-strategy: framework` (`application.yml`) is required.** Requests arrive
  through frontend-next's rewrite proxy, which replaces `Host` with the backend's own origin but
  sends `X-Forwarded-*`. Without it, every `{baseUrl}`-based Spring Security redirect (OAuth2
  `redirect_uri`, `defaultSuccessUrl`, post-logout) points at the backend, and the IdP rejects the
  SSO `redirect_uri`.
- **New org-scoped endpoints**: `OrgAccessInterceptor` gives membership (404) automatically for the
  standard path variables (`orgId`/`projectId`/`envId`/`kbId`/`conflictId`, `{id}` under
  `/conversations/`); body-scoped ids must call `OrgAccess` explicitly, and admin-only writes need
  `@PreAuthorize("@orgAccess.atLeast('ADMIN'|'OWNER')")`. The principal is always a
  `PlatformPrincipal` (platform `users.id`), so audit `actor_id` is a platform user id.
- **Audit NOT NULL trap**: `audit_log.organization_id` is NOT NULL. Any service calling
  `AuditService.record(...)` must resolve org/project from the environment first
  (`EnvironmentEntity.getProjectId()` → `ProjectRepository.findById(...).getOrganizationId()`).
  Passing `null` compiles fine and 500s the first time the endpoint is actually hit — no test
  catches it, only exercising the real write path.
- **Global exception handling**: `GlobalExceptionHandler` maps `IllegalArgumentException`→400,
  `NoSuchElementException`→404, everything else to a generic 500 (never leak internals like a
  wrapped `GitHubSyncException`). Use those two exceptions for intentional user-facing errors.
- **Agent `model` YAML field** is a model config slug (a legacy raw `ModelConfig.id` UUID still
  reads), never `"provider:modelName"`; the API returns `modelConfigId`. The sync tolerates
  blank/unresolvable refs (leaves `modelConfigId` null, doesn't fail the sync).
- **`Tool` has no `name` field** — only `slug`, `description`, `kind`, `jsonSchema`,
  `implementationBinding`. Use the slug as the display name.
- **CSRF**: `CookieCsrfTokenRepository.withHttpOnlyFalse()` must be paired with
  `new CsrfTokenRequestAttributeHandler()` (not the default `XorCsrfTokenRequestAttributeHandler`,
  which masks the cookie value) — the SPA reads the plain cookie, so the masked handler 403s every
  write.
- **Flyway and devtools**: devtools' restart reloads classes, not resources, so a new or edited
  migration isn't applied until a real process restart (`dev-run.sh` again). Editing an
  already-applied migration then fails `validate-on-migrate` with "Migration checksum mismatch";
  fix with Flyway's `repair()` (never a hand-edited `flyway_schema_history`), or just wipe the dev
  DB (it's disposable). Frozen, deployed migrations (`V3__integrations.sql`, `V8_2__handoff.sql`, …)
  are never edited: add a new one (see `platform-persistence/CLAUDE.md`).
- **The GitHub App is optional** (`GITHUB_*` stay placeholders after
  `infra/scripts/generate-env.sh`). A missing key only fails GitHub calls ("No platform-wide GitHub
  App is configured"); gitless and Gitea/GitLab projects don't need it.
