-- =====================================================================================
-- Language-model connections (docs/integrations-contract.md v2 §1, wizard 3.02/3.03).
--
-- A NEW versioned migration (never an edit to V1): the shared dev DB holds seeded data. V3 belongs
-- to the vector-store/reranker work; this is V4.
--
-- model_connections            one configured provider account per project (OpenAI, Anthropic, ...)
-- model_connection_environments  per-environment availability (enabled flag + last test)
-- model_configs.model_connection_id  each existing model_config row = one ENABLED model of a
--                              connection. Agents/KBs keep referencing model_configs.id, so nothing
--                              that reads model_configs changes shape.
--
-- Credentials. New connections store credential_ref = 'secrets.OPENAI_KEY' (an environment secret,
-- resolved per environment by CredentialRefResolver). Connections created by this migration from
-- pre-existing model_configs instead keep the LEGACY key path: credential_ref is NULL and
-- legacy_api_key_id points at the org-scoped, AES-encrypted api_keys row the configs already used.
-- The runtime (ModelCredentialResolver) uses the legacy key until the connection is edited in the
-- wizard, which requires a credentialRef (or a pasted value saved as an environment secret) and
-- clears legacy_api_key_id. api_keys rows are never copied or deleted here.
-- =====================================================================================

CREATE TABLE model_connections (
    id                        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id                uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    -- Catalog provider id (com.platform.application.modelconnection.LanguageModelProviders):
    -- OPENAI | ANTHROPIC | AZURE_OPENAI | BEDROCK | VERTEX_AI | OPENAI_COMPATIBLE | OLLAMA |
    -- GOOGLE_AI_GEMINI | MISTRAL_AI | HUGGING_FACE | WATSONX, or an OpenAI-compatible preset
    -- (GROQ | DEEPSEEK | TOGETHER | OPENROUTER | FIREWORKS | GITHUB_MODELS) whose model_configs run
    -- as provider OPENAI_COMPATIBLE.
    provider                  varchar(30) NOT NULL,
    name                      text NOT NULL,
    credential_ref            text,
    legacy_api_key_id         uuid REFERENCES api_keys(id) ON DELETE SET NULL,
    base_url                  text,          -- OPENAI_COMPATIBLE base URL / AZURE_OPENAI resource endpoint
    api_version               text,          -- AZURE_OPENAI api-version
    region                    text,          -- BEDROCK region / VERTEX_AI location
    cloud_project             text,          -- VERTEX_AI GCP project id / WATSONX project id
    max_output_tokens         integer,
    timeout_seconds           integer,
    retries                   integer,       -- retries AFTER the first attempt (model_configs.max_retries = retries + 1)
    fallback_model_config_id  uuid REFERENCES model_configs(id) ON DELETE SET NULL,
    last_test                 jsonb,         -- {status: PASSED|FAILED, at, failedEnvironment}
    created_at                timestamptz NOT NULL DEFAULT now(),
    updated_at                timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_model_connections_project_id ON model_connections(project_id);

CREATE TABLE model_connection_environments (
    model_connection_id  uuid NOT NULL REFERENCES model_connections(id) ON DELETE CASCADE,
    environment_id       uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    enabled              boolean NOT NULL DEFAULT true,
    last_test            jsonb,
    PRIMARY KEY (model_connection_id, environment_id)
);

CREATE INDEX idx_model_connection_environments_env ON model_connection_environments(environment_id);

-- role: DEFAULT_CHAT (new agents default to it) | DEFAULT_EMBEDDING (new KBs default to it) | NULL.
--       At most one of each per project — enforced by ModelConnectionService.
-- kind: CHAT_TOOLS | CHAT | REASONING | EMBEDDING (from discovery / the capabilities registry).
ALTER TABLE model_configs
    ADD COLUMN model_connection_id uuid REFERENCES model_connections(id) ON DELETE SET NULL,
    ADD COLUMN role                varchar(30),
    ADD COLUMN kind                varchar(20);

CREATE INDEX idx_model_configs_model_connection_id ON model_configs(model_connection_id);

-- ---------------------------------------------------------------------------------------
-- Wrap every existing project-scoped model_config in a connection.
--
-- Grouping: ONE connection per (project, provider, api key, base URL, api-version). That's what
-- the design means by a connection ("Anthropic · 3 models"): one provider account with several
-- models, not one card per model. Configs that differ in key or endpoint can't share a
-- connection's single credential/endpoint, so they get separate connections ("OpenAI 2").
-- Platform-wide configs (project_id IS NULL) aren't wrapped; connections are project-scoped and
-- those rows keep working exactly as before.
-- ---------------------------------------------------------------------------------------
CREATE TEMP TABLE _model_connection_groups ON COMMIT DROP AS
SELECT gen_random_uuid() AS connection_id, g.*,
       row_number() OVER (PARTITION BY g.project_id, g.connection_provider ORDER BY g.first_id) AS rn
FROM (
    SELECT project_id,
           provider                                   AS config_provider,
           provider                                   AS connection_provider,
           api_key_id,
           params ->> 'baseUrl'                       AS base_url,
           params ->> 'apiVersion'                    AS api_version,
           max(CASE WHEN (params ->> 'maxTokens') ~ '^[0-9]{1,9}$' THEN (params ->> 'maxTokens')::integer END)
                                                      AS max_output_tokens,
           greatest(max(max_retries) - 1, 0)          AS retries,
           (array_agg(fallback_model_config_id) FILTER (WHERE fallback_model_config_id IS NOT NULL))[1]
                                                      AS fallback_model_config_id,
           min(id::text)                              AS first_id
    FROM model_configs
    WHERE project_id IS NOT NULL
    GROUP BY project_id, provider, api_key_id, params ->> 'baseUrl', params ->> 'apiVersion'
) g;

INSERT INTO model_connections (id, project_id, provider, name, credential_ref, legacy_api_key_id, base_url,
                               api_version, max_output_tokens, retries, fallback_model_config_id)
SELECT connection_id, project_id, connection_provider,
       CASE connection_provider
           WHEN 'OPENAI' THEN 'OpenAI'
           WHEN 'ANTHROPIC' THEN 'Anthropic'
           WHEN 'AZURE_OPENAI' THEN 'Azure OpenAI'
           WHEN 'BEDROCK' THEN 'Amazon Bedrock'
           WHEN 'OPENAI_COMPATIBLE' THEN 'OpenAI-compatible'
           WHEN 'OLLAMA' THEN 'Ollama'
           ELSE connection_provider
       END || CASE WHEN rn > 1 THEN ' ' || rn ELSE '' END,
       NULL, api_key_id, base_url, api_version, max_output_tokens, retries, fallback_model_config_id
FROM _model_connection_groups;

UPDATE model_configs mc
SET model_connection_id = g.connection_id,
    kind = CASE WHEN mc.model_name ILIKE '%embed%' THEN 'EMBEDDING' ELSE 'CHAT' END
FROM _model_connection_groups g
WHERE mc.project_id = g.project_id
  AND mc.provider = g.config_provider
  AND mc.api_key_id IS NOT DISTINCT FROM g.api_key_id
  AND (mc.params ->> 'baseUrl') IS NOT DISTINCT FROM g.base_url
  AND (mc.params ->> 'apiVersion') IS NOT DISTINCT FROM g.api_version;

-- Existing configs were usable from every environment of their project; keep it that way.
INSERT INTO model_connection_environments (model_connection_id, environment_id, enabled)
SELECT c.id, e.id, true
FROM model_connections c
JOIN environments e ON e.project_id = c.project_id;
