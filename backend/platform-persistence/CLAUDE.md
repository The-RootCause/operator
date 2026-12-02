# CLAUDE.md — platform-persistence

JPA entities, Spring Data repositories, and the Flyway migration that materialize the domain model
into Postgres — the queryable runtime index described in [backend/CLAUDE.md](../CLAUDE.md)'s
"Domain model" section. See that file's module graph for where this sits.

## Dependency rules

Depends only on `platform-domain`. Consumed by `platform-application` and `platform-bootstrap`
(for component scanning/Flyway) — **never** by `platform-api` directly, per the root-documented
rule; anything an entity/enum here needs to expose to a controller must go through a
`platform-application` mapping first.

## Conventions

- **Migrations are versioned** (`db/migration/V<major>_<minor>__*.sql`, Flyway). Never edit an
  applied migration; add the next free version (check the directory for the latest first).
- **Mappers are MapStruct, one interface per entity** (`jpa/mapper/*Mapper.java` — `AgentMapper`,
  `ToolMapper`, `ModelConfigMapper`, `KnowledgeBaseMapper`), each a direct
  field-for-field mapping (see `ToolMapper`'s javadoc: "share field names"). This only works because
  `platform-domain` records and their `*Entity` counterparts are kept in lockstep field-for-field —
  add a field to one and forget the other, and MapStruct silently drops it at mapping time rather
  than failing the build (no `@Mapping` annotations exist anywhere to catch a mismatch).
- **Composite keys use `@Embeddable` `*Id` classes** for the many-to-many join entities:
  `AgentToolGrantId`, `AgentSubagentEdgeId`, `AgentKnowledgeBaseLinkId`. Lombok
  (`@Getter`/`@Setter`/`@EqualsAndHashCode`/`@NoArgsConstructor`/`@AllArgsConstructor`) generates
  their boilerplate — the one place in this module Lombok is used on entities at all.
- Every git-backed entity (`AgentEntity`, `ToolEntity`, `KnowledgeBaseEntity`, `FunctionEntity`)
  carries `sourceCommitSha`/`sourceBlobSha`/`syncStatus` columns — don't add a new git-tracked
  entity type without them; the merge/sync machinery in `platform-syncintegration`, the git
  adapters and `platform-application` depends on all four being present.
- `EnvironmentVariableEntity` (`environment_variables` table) and `ConversationStateEntity`
  (`conversation_state` table, `@EmbeddedId ConversationStateId(conversationId, key)` — same
  composite-key idiom as `AgentToolGrantId` etc.) back the tool variable system's `vars`/`state`
  namespaces (see `platform-langchain4j/CLAUDE.md`'s "Variable system" section). Neither is
  git-tracked, so neither carries the four sync columns above. `EnvironmentVariableEntity.value` is
  plaintext for `secret = false` rows and `base64(iv || AES-256-GCM ciphertext)` (via
  `platform-application`'s `AesGcmCipher`) for `secret = true` rows — encryption is entirely a
  `platform-application`-layer (`EnvironmentVariableService`) concern, never this entity's.
- `StateVariableDeclarationEntity` (`state_variable_declarations` table, plain `UUID` PK like
  `EnvironmentVariableEntity`, unique `(environment_id, key)`) is a **third, separate** table from
  the two above — a declarative registry describing what `{{state.*}}` keys an environment expects
  (`type`/`description`/`default_value jsonb`), the thing `vars` (`environment_variables`) and
  `input` (a tool's own JSON Schema) already had and `state` didn't. Never confuse this with
  `ConversationStateEntity`/`conversation_state`: that table holds a live value for one specific
  conversation; this one holds metadata with no `conversation_id` at all, scoped to the environment
  the same way `environment_variables` is. See `platform-application`'s
  `StateVariableService` javadoc and `ChatExecutionService.startConversation` (seeds a new
  conversation's `conversation_state` rows from here, once, at creation) for how the two connect.
