-- =====================================================================================
-- Models & data connections: vector databases + rerankers (docs/integrations-contract.md v2 §2-§4).
--
-- A NEW versioned migration on purpose (not an edit to V1__init.sql): the shared dev database
-- carries seeded demo data that must survive, and editing V1 in place would break its recorded
-- Flyway checksum. Purely additive. (Language-model connections are V4, owned separately.)
--
-- Credentials are NOT stored here: credential_ref is a reference like "secrets.QDRANT_KEY" to an
-- environment_variables row (is_secret = true), resolved per environment at use time — so the same
-- connection can work on main and report "no key" on staging.
-- =====================================================================================

-- Project-scoped external vector database. The built-in pgvector store (the platform's own
-- Postgres) is implicit and never a row here: a knowledge base with vector_database_id = NULL uses it.
--   connection         provider fields (url, region, jdbcUrl, schema, user, ...)
--   index_config       {mode CREATE|EXISTING, collectionName, embeddingModelConfigId, dimensions,
--                       similarity, separatePerEnvironment, metadataFields:[{name,type,filterable}]}
--   environment_state  {"<envId>": {"enabled": bool}} — environments skipped at save time are disabled
--   last_test          {status PASSED|FAILED, at, failedEnvironmentIds:[...]} of the test the save used
CREATE TABLE vector_database_connections (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id          uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    provider            varchar(40) NOT NULL,
    name                text NOT NULL,
    slug                text NOT NULL,
    connection          jsonb NOT NULL DEFAULT '{}'::jsonb,
    credential_ref      text,
    index_config        jsonb NOT NULL DEFAULT '{}'::jsonb,
    environment_state   jsonb NOT NULL DEFAULT '{}'::jsonb,
    last_test           jsonb,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_vector_database_connections_project_slug UNIQUE (project_id, slug)
);

CREATE INDEX idx_vector_database_connections_project_id ON vector_database_connections(project_id);

-- Project-scoped reranker (LangChain4j ScoringModel, or a custom HTTP scoring endpoint).
-- candidates / keep_top / min_score are the defaults a knowledge base inherits unless its own
-- retrieval_config overrides them. config: {baseUrl} or, for CUSTOM_HTTP, {url}.
CREATE TABLE reranker_connections (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id          uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    provider            varchar(40) NOT NULL,
    name                text NOT NULL,
    slug                text NOT NULL,
    credential_ref      text,
    model               text,
    candidates          integer NOT NULL DEFAULT 50,
    keep_top            integer NOT NULL DEFAULT 5,
    min_score           double precision,
    config              jsonb NOT NULL DEFAULT '{}'::jsonb,
    last_test           jsonb,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_reranker_connections_project_slug UNIQUE (project_id, slug)
);

CREATE INDEX idx_reranker_connections_project_id ON reranker_connections(project_id);

-- Knowledge base → vector database (NULL = built-in pgvector). ON DELETE RESTRICT: the API refuses
-- (409) to delete a connection a KB still uses; the FK is the backstop.
-- retrieval_config: {topK, minScore, rerankerId, rerankCandidates, rerankKeepTop, rerankMinScore},
-- all optional. needs_reindex: set when vector_database_id changes (vectors are never migrated
-- between stores), cleared by the next fully successful reindex.
ALTER TABLE knowledge_bases
    ADD COLUMN vector_database_id  uuid REFERENCES vector_database_connections(id) ON DELETE RESTRICT,
    ADD COLUMN retrieval_config    jsonb,
    ADD COLUMN needs_reindex       boolean NOT NULL DEFAULT false;

CREATE INDEX idx_knowledge_bases_vector_database_id ON knowledge_bases(vector_database_id);

-- Per-agent override of the KB's retrieval settings: {topK?, rerankerId? (uuid | "none"), rerankKeepTop?}.
-- NULL = inherit. A new column rather than reusing the pre-existing, never-runtime-read retrieval_config.
ALTER TABLE agent_knowledge_base_links
    ADD COLUMN retrieval_override jsonb;
