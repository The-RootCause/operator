# CLAUDE.md — platform-syncintegration

The provider-neutral git-sync layer. Two halves:

1. **Seam ports + DTOs** between the backend and the git providers — `platform-application`
   (consumer / port implementer) and the `platform-*-sync` adapter modules both depend on this
   module specifically so they never have to depend on each other.
2. **The shared sync engine** every provider uses — definition parsing, YAML serialization, the
   semantic diff, the provider-agnostic write path and the push-webhook path. These used to live in
   `platform-github-sync` despite being provider-neutral; they moved here so the GitHub module holds
   only GitHub-specific code.

See [backend/CLAUDE.md](../CLAUDE.md)'s module graph.

## Dependency rules

Depends on `platform-domain` plus a deliberately small set of libraries: `snakeyaml` (parsing /
serialization), `jackson-databind` (webhook payloads), `slf4j-api`, and plain `spring-web` (only
for `GitProviderWebhookController`'s `@RestController`/`@PostMapping`/`ResponseEntity`; not the Boot
web starter, same as the Gitea/GitLab adapter modules). **Never** `platform-persistence` (or any
JPA/Spring Data): anything Postgres-backed is a port here, implemented in `platform-application`.
No class here except the webhook controller is a Spring component — the engine beans are built by
`@Bean` methods in `platform-application`'s `gitprovider/GitSyncBeansConfig`; the
controller is picked up by `platform-bootstrap`'s component scan of `com.platform`.

## Package map

- **`com.platform.sync`** — the original three ports, each implemented on the other side of the seam:
  - `ConfigFileParser` — implemented by `sync.parsing.YamlConfigFileParser`. Parses one git-tracked
    file's contents (keyed by path) into a `ParsedEntity`.
  - `EnvironmentSyncListener` — implemented by `platform-application`'s `GitSyncEventHandler`.
    Called by `BranchSyncCoordinator` whenever an environment's branch head moves; the
    implementation re-parses changed files, upserts Postgres rows, and writes the `GITHUB` actor
    audit row in the same transaction.
  - `ConflictNotificationPort` — implemented by `platform-application`'s
    `ConflictNotificationServiceImpl` (persists a `sync_conflicts` row).
  - DTOs: `ChangeOrigin`, `ConflictKind`, `ConflictNotification`, and the `Parsed*` records
    (`ParsedEntity`, `ParsedAgent`, `ParsedTool`, `ParsedKnowledgeBase`, `ParsedFunction`,
    `ParsedSubagentRef`, ...).
- **`sync.definition`** — the pure half of the definition registry (`DefinitionKind`,
  `DefinitionKinds`, one kind per type: path layout, parse, canonical map, ref fields, secret lint).
- **`sync.git`** — the `GitProviderPort` seam (git-write-orchestrator ↔ provider-adapter): read
  file+sha at a ref, direct compare-and-swap write, branch creation, open-PR/MR. Implemented by
  `platform-github-sync` (`GitHubProviderAdapter`), `platform-gitlab-sync`
  (`GitLabProviderAdapter`), and `platform-gitea-sync` (`GiteaProviderAdapter`); resolved per write
  via `GitProviderRegistry`. DTOs: `GitRepoRef`, `GitFileContent`, `GitCommitResult`,
  `GitChangeRequestRef`, `GitProviderException`. See `backend/CLAUDE.md`'s "GitProviderPort"
  section for the full design and which adapters are live-verified.
- **`sync.parsing`** — `YamlConfigFileParser` (dispatches by file path across
  `agent.yaml`/`tool.yaml`/`kb.yaml`/`function.yaml`/`SKILL.md`/... through `DefinitionKinds`),
  `SkillMarkdown`, `GitBlobShaCalculator`.
- **`sync.serialize`** — `YamlEntitySerializer` (deterministic YAML out; round-trip tests live
  next to it).
- **`sync.diff`** — `SemanticDiffService` (entity-level diff between two refs, reports conflicts
  through `ConflictNotificationPort`).
- **`sync.write`** — `GitWriteService` (the commit/PR-creating write path; `proposeChange`'s
  `baseBlobSha=null` convention is documented in root `backend/CLAUDE.md`; resolves the adapter off
  the write target's `GitRef.provider()`), `CorrelationTrailer` (the git trailer that correlates a
  commit back to the UI action that produced it, so the webhook-driven re-sync recognizes its own
  write).
- **`sync.webhook`** — `BranchSyncCoordinator` (every provider's push lands here), the neutral
  `PushEvent` record, `GitProviderWebhookController` (`/webhooks/gitea`, `/webhooks/gitlab`),
  `ProviderPushPayloads` (Gitea/GitLab payload → `PushEvent`), `GitWebhookSecretVerifier`, and the
  `EnvironmentLookup` / `DeliveryDeduplicationPort` / `GitWebhookSecretResolver` ports (implemented
  in `platform-application`'s `gitprovider/`). GitHub's own controller, signature verifier and
  push/PR handlers stay in `platform-github-sync`.

## Convention

If you add a new git-tracked entity kind, its `Parsed*` record and its `DefinitionKind` go here
first — both `ConfigFileParser`'s real implementation (`sync.parsing.YamlConfigFileParser`) and its
consumer (`platform-application`'s `GitSyncEventHandler`) key off this module's shape, not the
other way around.
