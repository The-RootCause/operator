-- V1__init.sql
-- Postgres is a queryable runtime index over git-tracked entities (agents/tools/playbooks/
-- knowledge_bases), plus purely-Postgres identity, runtime, and audit state. See
-- docs/architecture.md section 1 for the full rationale.

CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS vector;
-- Case-insensitive text for emails/usernames (users table below).
CREATE EXTENSION IF NOT EXISTS citext;

-- =====================================================================================
-- Identity / org structure
-- =====================================================================================

CREATE TABLE organizations (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    name                text NOT NULL,
    slug                text NOT NULL UNIQUE,
    -- Email domain for auto-join (OrganizationQueryService.autoJoinByEmailDomain): a user with
    -- zero memberships whose VERIFIED (or SSO-sourced) email's domain matches this column
    -- (case-insensitively) becomes a plain MEMBER. Nullable + UNIQUE: Postgres allows any number
    -- of NULL rows under a UNIQUE constraint, so orgs with no configured domain never collide.
    domain              varchar(255) UNIQUE,
    created_at          timestamptz NOT NULL DEFAULT now()
);

-- ---- Platform-owned identity (Spring Security, no external IdP required) --------------------
-- Users, passwords (Spring's DelegatingPasswordEncoder format, e.g. `{bcrypt}$2a$...`), org
-- membership/roles, federated SSO identity links and login-failure lockout state all live here.
-- See platform-application's identity package and platform-api's security package.

CREATE TABLE users (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    email               citext NOT NULL UNIQUE,
    username            citext NOT NULL UNIQUE,
    display_name        text,
    -- NULL for SSO-only users (they can never password-login).
    password_hash       text,
    enabled             boolean NOT NULL DEFAULT true,
    email_verified      boolean NOT NULL DEFAULT false,
    created_at          timestamptz NOT NULL DEFAULT now(),
    last_login_at       timestamptz
);

CREATE TABLE organization_members (
    organization_id     uuid NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    user_id             uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role                varchar(20) NOT NULL CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER')),
    created_at          timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, user_id)
);
CREATE INDEX organization_members_user_idx ON organization_members (user_id);

-- One row per (SSO provider registration, upstream subject) -> platform user. JIT-provisioned by
-- SsoProvisioningService on first federated login.
CREATE TABLE user_identities (
    id                          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                     uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    provider_registration_id    text NOT NULL,
    subject                     text NOT NULL,
    email                       citext,
    created_at                  timestamptz NOT NULL DEFAULT now(),
    last_login_at               timestamptz,
    UNIQUE (provider_registration_id, subject)
);
CREATE INDEX user_identities_user_idx ON user_identities (user_id);

-- Brute-force lockout state for POST /auth/login, keyed by the (lower-cased) login string the
-- client submitted - so unknown usernames are throttled exactly like real ones.
CREATE TABLE login_attempts (
    login_key           citext PRIMARY KEY,
    failure_count       integer NOT NULL DEFAULT 0,
    last_failure_at     timestamptz,
    locked_until        timestamptz
);

-- Per-org SSO provider (OIDC or SAML) backing the DB-backed ClientRegistrationRepository /
-- RelyingPartyRegistrationRepository. One provider per org. registration_id is
-- `org-<slug>-oidc` / `org-<slug>-saml` and appears in the callback URLs the IdP admin registers.
CREATE TABLE org_sso_providers (
    id                          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id             uuid NOT NULL UNIQUE REFERENCES organizations(id) ON DELETE CASCADE,
    registration_id             text NOT NULL UNIQUE,
    kind                        varchar(10) NOT NULL CHECK (kind IN ('OIDC', 'SAML')),
    -- OIDC: issuer URL. SAML: IdP entity id.
    issuer                      text,
    client_id                   text,
    -- AES-GCM (AesGcmCipher / API_KEY_ENCRYPTION_SECRET), never returned by the API.
    client_secret_encrypted     bytea,
    -- Email domains routed to this provider by /auth/sso-discovery (lower-case).
    domains                     text[] NOT NULL DEFAULT '{}',
    enabled                     boolean NOT NULL DEFAULT true,
    -- Discovered/derived non-secret metadata (OIDC endpoints, SAML SSO URL + cert, ...).
    config                      jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at                  timestamptz NOT NULL DEFAULT now(),
    updated_at                  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE api_keys (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id     uuid NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    scope               varchar(20) NOT NULL, -- 'PLATFORM' | 'PROVIDER'
    provider            varchar(30),          -- OPENAI | ANTHROPIC | AZURE_OPENAI | BEDROCK | OLLAMA, when scope = PROVIDER
    name                text NOT NULL,
    encrypted_value     bytea NOT NULL,
    created_by_principal text NOT NULL,
    last_used_at        timestamptz,
    revoked_at          timestamptz
);

CREATE INDEX idx_api_keys_organization_id ON api_keys(organization_id);

-- =====================================================================================
-- Org-scoped GitHub App configuration (org_github_app_configs)
--
-- Lets a self-hoster bring their own GitHub App per organization instead of relying solely on the
-- platform-wide App configured via GITHUB_APP_ID/GITHUB_APP_PRIVATE_KEY_PATH/GITHUB_WEBHOOK_SECRET
-- env vars (still read by com.platform.githubsync.app.EnvGitHubAppCredentialsProvider, which now
-- serves purely as the fallback for an org with no row here — see
-- com.platform.application.github.OrgAwareGitHubAppCredentialsProvider). One row per organization
-- (a GitHub App installation is inherently account/org-wide on GitHub's own side, so one App
-- covers every project under that org). encrypted_private_key/encrypted_webhook_secret follow the
-- exact same storage convention as environment_variables.value for is_secret = true rows:
-- base64(iv || AES-256-GCM ciphertext) via platform-application's AesGcmCipher, decrypted again
-- on demand (never one-way hashed like runtime_api_keys — this platform needs the real PEM/secret
-- back to actually authenticate to GitHub).
-- =====================================================================================

CREATE TABLE org_github_app_configs (
    id                        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id           uuid NOT NULL UNIQUE REFERENCES organizations(id) ON DELETE CASCADE,
    app_id                    text NOT NULL,
    encrypted_private_key     text NOT NULL,
    encrypted_webhook_secret  text NOT NULL,
    created_at                timestamptz NOT NULL DEFAULT now(),
    updated_at                timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE projects (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id         uuid NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    name                    text NOT NULL,
    slug                    text NOT NULL,
    -- Which git hosting API this project's repo lives on — see com.platform.domain.GitProvider.
    -- Determines which GitProviderPort (com.platform.sync.git) implementation
    -- GitChangeProposalService resolves via GitProviderRegistry for this project's writes.
    -- Defaults to GITHUB so every pre-existing row (all of them, pre-release) stays exactly as
    -- before with zero migration/backfill needed.
    git_provider            varchar(20) NOT NULL DEFAULT 'GITHUB',
    -- github_repo_owner/github_repo_name/github_installation_id are deliberately NOT renamed to
    -- generic git_repo_* names despite now backing GitLab/Gitea projects too: their field names
    -- are the literal JSON keys of ProjectSummary/CreateProjectRequest (platform-api's public
    -- REST contract) per root CLAUDE.md's "frontend DTOs must match the real backend shape"
    -- rule — renaming the column would force renaming the wire field too. The "owner"/"name"
    -- shape they hold is genuinely provider-neutral (a GitLab project path or a Gitea repo is
    -- just as much an owner/name pair as a GitHub repo), so for a GITLAB/GITEA project these two
    -- columns simply hold that provider's owner/repo instead. github_installation_id stays
    -- meaningful only for GITHUB (GitHub App per-installation auth); GitLab/Gitea auth in this
    -- self-hosted setup is a single global bot credential per provider from application.yml/env
    -- (gitlab.token, gitea.username/password), not a per-project row — documented limitation,
    -- see backend/platform-gitlab-sync and backend/platform-gitea-sync CLAUDE.md notes.
    github_repo_owner       text,
    github_repo_name        text,
    github_installation_id  bigint,
    created_at              timestamptz NOT NULL DEFAULT now(),
    UNIQUE(organization_id, slug)
);

CREATE INDEX idx_projects_organization_id ON projects(organization_id);

CREATE TABLE environments (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id          uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name                text NOT NULL,
    branch_name         text NOT NULL,
    is_default          boolean NOT NULL DEFAULT false,
    protected           boolean NOT NULL DEFAULT false,
    write_mode          varchar(20) NOT NULL DEFAULT 'DIRECT', -- 'DIRECT' | 'PULL_REQUEST'
    protection_level    varchar(50) NOT NULL DEFAULT 'open',
    head_commit_sha     text,
    last_synced_at      timestamptz,
    created_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE(project_id, branch_name)
);

CREATE INDEX idx_environments_project_id ON environments(project_id);

-- =====================================================================================
-- Model configs (referenced by agents, knowledge_bases; references api_keys)
-- =====================================================================================

CREATE TABLE model_configs (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id      uuid REFERENCES projects(id) ON DELETE SET NULL,
    provider        varchar(30) NOT NULL, -- OPENAI | ANTHROPIC | AZURE_OPENAI | BEDROCK | OLLAMA | OPENAI_COMPATIBLE
    model_name      text NOT NULL,
    params          jsonb,
    api_key_id      uuid REFERENCES api_keys(id) ON DELETE SET NULL,
    -- Fallback model chains: if this config's primary LLM call fails max_retries times in a row
    -- (with exponential backoff between attempts), the runtime falls back to
    -- fallback_model_config_id, which may itself carry its own fallback (a chain). Self-referential
    -- FK, resolvable within the same CREATE TABLE statement. ON DELETE SET NULL (not RESTRICT/CASCADE)
    -- so deleting a model config that happens to be someone's fallback target just breaks that one
    -- link rather than blocking the delete or cascading further deletes. Cycle safety (A -> B -> A)
    -- is enforced at the application layer (ModelConfigQueryService, save-time; ModelFallbackChainResolver,
    -- runtime defense in depth) — not something a plain FK constraint can express.
    fallback_model_config_id uuid REFERENCES model_configs(id) ON DELETE SET NULL,
    max_retries                integer NOT NULL DEFAULT 3,
    retry_initial_delay_ms     bigint NOT NULL DEFAULT 500,
    retry_backoff_multiplier   double precision NOT NULL DEFAULT 2.0
);

CREATE INDEX idx_model_configs_project_id ON model_configs(project_id);
CREATE INDEX idx_model_configs_api_key_id ON model_configs(api_key_id);
CREATE INDEX idx_model_configs_fallback_model_config_id ON model_configs(fallback_model_config_id);

-- =====================================================================================
-- Environment variables — human-managed, environment-scoped "common variables" a tool's
-- {{vars.*}} template namespace resolves against (read-only from a tool's perspective).
-- `value` holds plaintext for is_secret=false rows, and base64(iv || AES-256-GCM ciphertext)
-- (the same encoding/format ApiKeyService/AesGcmCipher use for api_keys.encrypted_value,
-- just base64-encoded to fit a text column instead of bytea) for is_secret=true rows.
-- =====================================================================================

CREATE TABLE environment_variables (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id  uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    key             text NOT NULL,
    value           text,
    is_secret       boolean NOT NULL DEFAULT false,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE(environment_id, key)
);

CREATE INDEX idx_environment_variables_environment_id ON environment_variables(environment_id);

-- =====================================================================================
-- Declared state-variable registry (`state_variable_declarations`)
--
-- A declarative registry for the `{{state.*}}` namespace, mirroring what `environment_variables`
-- already is for `{{vars.*}}` and a tool's own JSON Schema already is for `{{input.*}}`. This is
-- deliberately NOT the same table as `conversation_state` below: `conversation_state` is the
-- per-conversation, runtime, mutable key/value store a JAVASCRIPT tool's `state.set` writes to;
-- this table is environment-scoped metadata describing what state keys an environment *expects* —
-- their type/description/default value — independent of any single conversation. See
-- `ChatExecutionService.startConversation`, which seeds a new conversation's `conversation_state`
-- rows from this table's `default_value` where one is set.
--
-- `type` mirrors JSON Schema primitive types (STRING/NUMBER/BOOLEAN/OBJECT), for consistency with
-- how a tool's `input.*` params are typed. `default_value` is jsonb so it can hold any of those
-- shapes without a second per-type column.
-- =====================================================================================

CREATE TABLE state_variable_declarations (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id  uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    key             text NOT NULL,
    type            text NOT NULL, -- STRING | NUMBER | BOOLEAN | OBJECT
    description     text,
    default_value   jsonb,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE(environment_id, key)
);

CREATE INDEX idx_state_variable_declarations_environment_id ON state_variable_declarations(environment_id);

-- =====================================================================================
-- Agents + grants/edges
-- =====================================================================================

CREATE TABLE agents (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id      uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    slug                text NOT NULL,
    file_path           text NOT NULL,
    name                text NOT NULL,
    description         text,
    instructions_text   text,
    model_config_id     uuid REFERENCES model_configs(id) ON DELETE SET NULL,
    parent_agent_id     uuid REFERENCES agents(id) ON DELETE SET NULL,
    spec                jsonb,
    source_commit_sha   text,
    source_blob_sha     text,
    sync_status         varchar(20) NOT NULL DEFAULT 'CLEAN', -- CLEAN | DIRTY | CONFLICT
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE(environment_id, slug)
);

CREATE INDEX idx_agents_environment_id ON agents(environment_id);
CREATE INDEX idx_agents_model_config_id ON agents(model_config_id);
CREATE INDEX idx_agents_parent_agent_id ON agents(parent_agent_id);

-- =====================================================================================
-- Tools (created before agent_tool_grants, which references it)
-- =====================================================================================

CREATE TABLE tools (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id          uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    slug                    text NOT NULL,
    file_path               text NOT NULL,
    kind                    varchar(30) NOT NULL, -- HTTP | MCP_SERVER | JAVA_BEAN | LANGCHAIN4J_BUILTIN
    json_schema             jsonb,
    description             text,
    implementation_binding  jsonb,
    param_bindings          jsonb, -- tool-level default parameter bindings, keyed by json_schema property name;
                                    -- see backend/platform-langchain4j/CLAUDE.md's "Per-grant parameter bindings"
    trigger_guidance        text,   -- natural-language "when to use this tool" guidance, folded into the
                                    -- function-calling description (ToolSpecFactoryImpl.specificationFor)
    source_commit_sha       text,
    source_blob_sha         text,
    sync_status             varchar(20) NOT NULL DEFAULT 'CLEAN',
    updated_at              timestamptz NOT NULL DEFAULT now(),
    UNIQUE(environment_id, slug)
);

CREATE INDEX idx_tools_environment_id ON tools(environment_id);

CREATE TABLE agent_tool_grants (
    agent_id    uuid NOT NULL REFERENCES agents(id) ON DELETE CASCADE,
    tool_id     uuid NOT NULL REFERENCES tools(id) ON DELETE CASCADE,
    constraints jsonb,
    PRIMARY KEY(agent_id, tool_id)
);

CREATE INDEX idx_agent_tool_grants_tool_id ON agent_tool_grants(tool_id);

CREATE TABLE agent_subagent_edges (
    parent_agent_id     uuid NOT NULL REFERENCES agents(id) ON DELETE CASCADE,
    child_agent_id      uuid NOT NULL REFERENCES agents(id) ON DELETE CASCADE,
    can_delegate        boolean NOT NULL DEFAULT false,
    can_read_output     boolean NOT NULL DEFAULT false,
    is_visible          boolean NOT NULL DEFAULT true,
    PRIMARY KEY(parent_agent_id, child_agent_id)
);

CREATE INDEX idx_agent_subagent_edges_child_agent_id ON agent_subagent_edges(child_agent_id);

-- =====================================================================================
-- Playbooks
-- =====================================================================================

CREATE TABLE playbooks (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id      uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    slug                text NOT NULL,
    file_path           text NOT NULL,
    graph               jsonb,
    source_commit_sha   text,
    source_blob_sha     text,
    sync_status         varchar(20) NOT NULL DEFAULT 'CLEAN',
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE(environment_id, slug)
);

CREATE INDEX idx_playbooks_environment_id ON playbooks(environment_id);

-- =====================================================================================
-- Knowledge bases
-- =====================================================================================

CREATE TABLE knowledge_bases (
    id                          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id              uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    slug                        text NOT NULL,
    file_path                   text NOT NULL,
    embedding_model_config_id   uuid REFERENCES model_configs(id) ON DELETE SET NULL,
    chunking_config             jsonb,
    vector_store_ref            text,
    source_commit_sha           text,
    -- Added alongside source_commit_sha: every other git-backed entity (agents/tools/playbooks)
    -- already carries both columns (see platform-persistence/CLAUDE.md's "every git-backed entity
    -- carries sourceCommitSha/sourceBlobSha/syncStatus" convention) -- knowledge_bases was missing
    -- this one, which is what let a direct-commit create/update anchor sync_status=CLEAN without
    -- ever recording a real blob sha to compare a subsequent edit's optimistic-concurrency check
    -- against.
    source_blob_sha             text,
    sync_status                 varchar(20) NOT NULL DEFAULT 'CLEAN',
    updated_at                  timestamptz NOT NULL DEFAULT now(),
    last_refreshed_at           timestamptz,
    -- Vector dimension of the embedding model actually used the last time this KB's pgvector
    -- table was (re)created (set on every successful reindex, alongside last_refreshed_at) — null
    -- until the first successful reindex. Display/diagnostics only; pgvector itself fixes a
    -- table's dimension at CREATE TABLE time, so this column is not consulted to decide anything —
    -- it's KnowledgeIngestionService's own embedding-model-changed detection (comparing the KB's
    -- previous vs. new embedding_model_config_id) that decides when a full table rebuild
    -- (dropTableFirst) is required, not this recorded number.
    embedding_dimension         integer,
    UNIQUE(environment_id, slug)
);

CREATE INDEX idx_knowledge_bases_environment_id ON knowledge_bases(environment_id);
CREATE INDEX idx_knowledge_bases_embedding_model_config_id ON knowledge_bases(embedding_model_config_id);

CREATE TABLE kb_sources (
    id                          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    knowledge_base_id           uuid NOT NULL REFERENCES knowledge_bases(id) ON DELETE CASCADE,
    source_type                 varchar(30) NOT NULL,
    uri                         text,
    checksum                    text,
    last_ingested_commit_sha    text
);

CREATE INDEX idx_kb_sources_knowledge_base_id ON kb_sources(knowledge_base_id);

CREATE TABLE kb_documents (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    kb_source_id        uuid NOT NULL REFERENCES kb_sources(id) ON DELETE CASCADE,
    status              varchar(20) NOT NULL DEFAULT 'PENDING',
    chunk_count         int NOT NULL DEFAULT 0,
    last_embedded_at    timestamptz
);

CREATE INDEX idx_kb_documents_kb_source_id ON kb_documents(kb_source_id);

CREATE TABLE agent_knowledge_base_links (
    agent_id            uuid NOT NULL REFERENCES agents(id) ON DELETE CASCADE,
    knowledge_base_id   uuid NOT NULL REFERENCES knowledge_bases(id) ON DELETE CASCADE,
    retrieval_config     jsonb,
    PRIMARY KEY(agent_id, knowledge_base_id)
);

CREATE INDEX idx_agent_kb_links_knowledge_base_id ON agent_knowledge_base_links(knowledge_base_id);

-- =====================================================================================
-- Environment fork snapshots (`environment_fork_snapshots`)
--
-- Durable merge-base capture for forking a GITLESS environment (a project with no
-- github_repo_owner/github_repo_name — see the "Gitless projects" comment on the `projects` table
-- above). A git-backed fork's merge-base is simply the commit the new branch was created from;
-- there is no such commit without git, so EnvironmentQueryService.create's deep-copy path (via
-- EnvironmentForkService.deepCopyEnvironmentContent) captures a real, frozen content snapshot of
-- each copied agent/tool/knowledge_base row into this table instead, at the moment of the copy.
-- This is a snapshot, not a live pointer: it must survive later edits to either the source or the
-- forked environment's own rows completely unchanged, so a later three-way diff/merge pass (a
-- separate, follow-up piece of work building on this table) has a stable, fixed base to compare
-- both sides against.
--
-- entity_id is the COPY's id — the row that now actually lives in environment_id (the new/forked
-- environment); source_entity_id is the original row's id in source_environment_id as of fork time.
-- The two differ because the deep copy mints a fresh UUID for every row it copies (agents/tools/
-- knowledge bases are never copied with their source ids intact). content is a canonical
-- field-for-field JSON snapshot of the entity's semantically-relevant fields only (name/
-- description/instructions/model ref for an agent; description/kind/json_schema/
-- implementation_binding/param_bindings/trigger_guidance for a tool; embedding_model_config_id/
-- chunking_config for a knowledge base) — deliberately excluding non-semantic columns like id/
-- environment_id/sync_status/source_commit_sha/source_blob_sha/timestamps, which are write-path
-- bookkeeping, not content a merge should ever diff on. content_hash is a sha-256 hex digest of
-- that same JSON, so a later diff pass can cheaply detect "nothing changed since fork" for an
-- entity without deserializing and deep-comparing the full JSON body every time.
--
-- No FK on entity_id/source_entity_id: entity_type determines which of the three tables entity_id
-- actually points into, so a single FK column can't target all three — same rationale as
-- audit_log's entity_id having no FK. environment_id DOES carry a real FK (ON DELETE CASCADE)
-- since a snapshot is meaningless once the forked environment itself is deleted;
-- source_environment_id also cascades for the same reason, even though by the time this matters
-- the snapshot's own content is already a self-contained copy, not a live read of the source.
--
-- Queried per (environment_id, entity_type, entity_id) — the UNIQUE constraint below doubles as
-- that lookup's index, and its (environment_id, entity_type) prefix also serves "every snapshot
-- for this environment's agents" without a extra index.
-- =====================================================================================

CREATE TABLE environment_fork_snapshots (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id          uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    source_environment_id   uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    entity_type             varchar(20) NOT NULL, -- AGENT | TOOL | KNOWLEDGE_BASE
    entity_id               uuid NOT NULL,
    source_entity_id        uuid NOT NULL,
    content_hash            text NOT NULL,
    content                 jsonb NOT NULL,
    created_at              timestamptz NOT NULL DEFAULT now(),
    UNIQUE(environment_id, entity_type, entity_id)
);

CREATE INDEX idx_environment_fork_snapshots_source_environment_id ON environment_fork_snapshots(source_environment_id);

-- =====================================================================================
-- Audit log (deliberately no FK constraints on organization/project/environment ids: audit
-- rows must survive deletion of the entities they describe)
-- =====================================================================================

CREATE TABLE audit_log (
    id                  bigserial PRIMARY KEY,
    organization_id     uuid NOT NULL,
    project_id          uuid,
    environment_id      uuid,
    actor_type          varchar(20) NOT NULL, -- USER | GITHUB | SYSTEM | AGENT
    actor_id            text,
    actor_email         text, -- resolved from the authenticated Authentication at write time; only ever set for actor_type = USER, null for AGENT/SYSTEM/GITHUB rows and for rows predating this column
    action              varchar(100) NOT NULL,
    entity_type         text,
    entity_id           uuid,
    before               jsonb,
    after                jsonb,
    git_commit_sha       text,
    correlation_id       uuid,
    occurred_at          timestamptz NOT NULL DEFAULT now(),
    ip_address           text
);

CREATE INDEX idx_audit_log_organization_id ON audit_log(organization_id);
CREATE INDEX idx_audit_log_project_id ON audit_log(project_id);
CREATE INDEX idx_audit_log_environment_id ON audit_log(environment_id);
CREATE INDEX idx_audit_log_correlation_id ON audit_log(correlation_id);
CREATE INDEX idx_audit_log_occurred_at ON audit_log(occurred_at);

-- =====================================================================================
-- Conversations / execution traces
-- =====================================================================================

CREATE TABLE conversations (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    agent_id        uuid NOT NULL REFERENCES agents(id) ON DELETE CASCADE,
    environment_id  uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    principal_id    text NOT NULL,
    status          varchar(20) NOT NULL DEFAULT 'ACTIVE',
    -- Real, backend-tracked conversation turn-state machine: IDLE | RUNNING | WAITING_ON_TOOL |
    -- DELEGATING | ERRORED (see com.platform.persistence.jpa.entity.ConversationTurnState).
    -- Deliberately a different column from `status` above (that one is dead — hardcoded 'ACTIVE'
    -- since day one, kept free for a possible future different concept like archived/ended) and
    -- a different concept entirely from `conversation_state` below (the per-conversation
    -- `{{state.*}}` KV store a JS/HTTP tool reads/writes) despite the similar name. Written from
    -- ChatExecutionService.streamTurn/persistTurnCompletion/persistTurnError at five real
    -- transition sites; a finished turn folds back to IDLE rather than a separate COMPLETED state.
    current_state   varchar(20) NOT NULL DEFAULT 'IDLE',
    -- Generic scaffold for a future non-participating writer (e.g. an intent classifier) to attach
    -- structured data to a conversation without another schema change. No classifier/pipeline
    -- exists yet — storage + PATCH /api/v1/conversations/{id}/metadata (shallow key-set merge) is
    -- the entire scope of this pass.
    metadata        jsonb,
    created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_conversations_agent_id ON conversations(agent_id);
CREATE INDEX idx_conversations_environment_id ON conversations(environment_id);

CREATE TABLE conversation_messages (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id     uuid NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    role                varchar(20) NOT NULL,
    content             text,
    tool_calls          jsonb,
    created_at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_conversation_messages_conversation_id ON conversation_messages(conversation_id);

-- Conversation-scoped mutable key-value store a tool (currently only JAVASCRIPT-kind tools, via
-- their `state.get(key)`/`state.set(key, value)` sandbox globals) can read and write over the
-- conversation's lifetime — the `{{state.*}}` template namespace resolves against this table too,
-- read-only, for HTTP tools. No FK-cascade-driven cleanup concern beyond `conversations` itself:
-- deleting a conversation deletes its state right along with it.
CREATE TABLE conversation_state (
    conversation_id uuid NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    key             text NOT NULL,
    value           jsonb,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(conversation_id, key)
);

CREATE TABLE agent_execution_traces (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id     uuid NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    agent_id            uuid NOT NULL REFERENCES agents(id) ON DELETE CASCADE,
    parent_trace_id     uuid REFERENCES agent_execution_traces(id) ON DELETE SET NULL,
    span_type           varchar(20) NOT NULL, -- LLM_CALL | TOOL_CALL | RETRIEVAL | DELEGATION | CONVERSATION_INIT | STATE_UPDATE
    input               jsonb,
    output              jsonb,
    latency_ms          int,
    tokens_in           int,
    tokens_out          int,
    error               text,
    started_at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_agent_execution_traces_conversation_id ON agent_execution_traces(conversation_id);
CREATE INDEX idx_agent_execution_traces_agent_id ON agent_execution_traces(agent_id);
CREATE INDEX idx_agent_execution_traces_parent_trace_id ON agent_execution_traces(parent_trace_id);

-- =====================================================================================
-- Sync conflicts / webhook ingestion
-- =====================================================================================

CREATE TABLE sync_conflicts (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id          uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    entity_type             text NOT NULL,
    entity_id               uuid NOT NULL,
    kind                    varchar(30) NOT NULL, -- STALE_BASE | GIT_MERGE_CONFLICT | SEMANTIC_CONFLICT
    base_sha                text,
    ours_sha                text,
    theirs_sha              text,
    status                  varchar(20) NOT NULL DEFAULT 'OPEN',
    resolution_strategy     text,
    resolved_by             text,
    resolved_at             timestamptz
);

CREATE INDEX idx_sync_conflicts_environment_id_status ON sync_conflicts(environment_id, status);

CREATE TABLE webhook_deliveries (
    delivery_id     varchar(100) PRIMARY KEY,
    event_type      text NOT NULL,
    received_at     timestamptz NOT NULL DEFAULT now(),
    status          varchar(30) NOT NULL,
    project_id      uuid REFERENCES projects(id) ON DELETE SET NULL
);

CREATE INDEX idx_webhook_deliveries_project_id ON webhook_deliveries(project_id);

CREATE TABLE webhook_inbox (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    delivery_id     varchar(100) NOT NULL,
    event_type      text NOT NULL,
    payload         jsonb NOT NULL,
    status          varchar(20) NOT NULL DEFAULT 'PENDING',
    attempts        int NOT NULL DEFAULT 0,
    created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_webhook_inbox_delivery_id ON webhook_inbox(delivery_id);
CREATE INDEX idx_webhook_inbox_status ON webhook_inbox(status);

-- =====================================================================================
-- Runtime API keys: customer-facing keys that authenticate INBOUND calls to the
-- Voiceflow-compatible /v1/stable/conversation/{userId} endpoint (see platform-api's
-- SecurityConfig / RuntimeApiKeyAuthenticationFilter). Deliberately distinct from `api_keys`
-- above, which stores OUTBOUND provider keys (OpenAI/Anthropic/etc.), reversibly encrypted so
-- they can be decrypted for outbound calls. A runtime API key is the opposite direction and the
-- opposite security model: one-way hashed (key_hash, SHA-256 of the full "rtk_live_..." secret),
-- never reversible, the same way GitHub/Stripe personal tokens work. Only key_prefix (shown in
-- the UI for identification, like Stripe's `sk_live_XXXX...`) and key_hash are ever stored; the
-- plaintext secret is generated once at creation time and never persisted or recoverable.
-- =====================================================================================

CREATE TABLE runtime_api_keys (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id      uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name            text NOT NULL,
    key_prefix      text NOT NULL,
    key_hash        text NOT NULL UNIQUE,
    created_at      timestamptz NOT NULL DEFAULT now(),
    revoked_at      timestamptz
);

CREATE INDEX idx_runtime_api_keys_project_id ON runtime_api_keys(project_id);

-- =====================================================================================
-- Environment main/entry agent
--
-- The single designated agent that receives all inbound conversation turns for an environment by
-- default (it can answer directly or delegate to other agents it's configured to see via
-- agent_subagent_edges). Nullable — an environment has no main agent until one is explicitly set
-- via PATCH /api/v1/environments/{envId}. Added with ALTER TABLE (not inline in the `environments`
-- table definition above) because `agents` doesn't exist yet at that point in this file.
-- =====================================================================================

ALTER TABLE environments ADD COLUMN main_agent_id uuid REFERENCES agents(id) ON DELETE SET NULL;

CREATE INDEX idx_environments_main_agent_id ON environments(main_agent_id);

-- =====================================================================================
-- Traffic splits: percentage-based, per-conversation routing of a source environment's inbound
-- traffic to a different target environment, with consistent routing per external user id (same
-- user always lands in the same variant — see platform-application's TrafficSplitResolver, which
-- computes a stable hash of the user id rather than randomizing per request). A source environment
-- may have more than one row (e.g. a disabled historical rule kept for audit), but only the first
-- enabled row the resolver finds for a given source is actually applied.
-- =====================================================================================

CREATE TABLE environment_traffic_splits (
    id                          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    source_environment_id       uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    target_environment_id       uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    percentage                  int NOT NULL CHECK (percentage BETWEEN 0 AND 100),
    enabled                     boolean NOT NULL DEFAULT true,
    created_at                  timestamptz NOT NULL DEFAULT now(),
    updated_at                  timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_environment_traffic_splits_source_environment_id ON environment_traffic_splits(source_environment_id);
CREATE INDEX idx_environment_traffic_splits_target_environment_id ON environment_traffic_splits(target_environment_id);

-- =====================================================================================
-- Outbound webhook subscriptions: notify external HTTP endpoints about conversation
-- lifecycle events (conversation.started/ended, message.received/sent, tool.called) — the
-- Voiceflow-style "webhook" integration feature. Deliberately distinct from `webhook_deliveries`/
-- `webhook_inbox` above, which back INBOUND GitHub App webhook delivery deduplication, a
-- completely unrelated feature.
--
-- `secret` holds `base64(iv || AES-256-GCM ciphertext)` of the plaintext `whsec_...` signing
-- secret shown to the caller exactly once at creation time — the same cipher/encoding
-- `environment_variables.value` uses for `is_secret = true` rows (see
-- com.platform.application.crypto.AesGcmCipher) — reversible, because delivery needs the live
-- plaintext secret to compute each request's HMAC-SHA256 signature.
--
-- `event_types` is a JSON array of wire event-type strings (e.g. ["conversation.started",
-- "message.sent"]) matched against com.platform.application.webhook.WebhookEventType#wireValue().
-- =====================================================================================

CREATE TABLE webhook_subscriptions (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id  uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    url             text NOT NULL,
    secret          text NOT NULL,
    event_types     jsonb NOT NULL,
    enabled         boolean NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_webhook_subscriptions_environment_id ON webhook_subscriptions(environment_id);

-- Delivery-history table: one row per delivery attempt (success or failure), for debugging.
CREATE TABLE webhook_subscription_deliveries (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    webhook_subscription_id uuid NOT NULL REFERENCES webhook_subscriptions(id) ON DELETE CASCADE,
    event_type              text NOT NULL,
    request_body            jsonb NOT NULL,
    response_status         int,
    error                   text,
    delivered_at            timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_webhook_subscription_deliveries_subscription_id ON webhook_subscription_deliveries(webhook_subscription_id);

-- =====================================================================================
-- Subagent edge entry/exit conditions: natural-language delegation signals surfaced to the LLM
-- (see platform-langchain4j's DelegatingSubagentTool) — entry_condition informs the parent's
-- delegation-tool description of WHEN to hand off to this child; exit_condition describes when
-- the child's task is considered complete, folded into the delegated task text the child receives.
-- Both nullable — existing edges/new edges with no extra guidance fall back to just the child
-- agent's own name/description, same as before this migration.
-- =====================================================================================

ALTER TABLE agent_subagent_edges ADD COLUMN entry_condition text;
ALTER TABLE agent_subagent_edges ADD COLUMN exit_condition text;
