-- Retrieval upgrade + transcript translation (docs/retrieval.md, docs/transcript-translation.md).
--
-- Retrieval: the new KB settings (retrieval.mode / minRelevance / llmRerankModelConfigId /
-- keywordLanguage / weakHitThreshold) and the agent-grant minRelevance / weakHitThreshold override
-- live in the existing jsonb columns
-- (knowledge_bases.retrieval_config, agent_knowledge_base_links.retrieval_override); no schema change.
-- The hybrid full-text GIN index is created per vector table at first use (the tables are created
-- dynamically per KB, so a migration can't name them).
--
-- Utility model: the project's explicit chat model for helper calls (translation, query rewrite, LLM
-- re-ranking defaults) — null = automatic (cheapest non-reasoning chat model of the project).
ALTER TABLE projects
    ADD COLUMN utility_model_config_id uuid REFERENCES model_configs(id) ON DELETE SET NULL;
--
-- Translation cache: one row per (message, target language). content_sha256 is the hash of the
-- message text that was translated, so an edited message is re-translated instead of served stale.
CREATE TABLE message_translations (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    message_id        uuid NOT NULL REFERENCES conversation_messages(id) ON DELETE CASCADE,
    target_language   varchar(16) NOT NULL,
    content_sha256    varchar(64) NOT NULL,
    translated_text   text NOT NULL,
    -- Detected language of the original, as reported by the model (BCP 47-ish, may be null).
    source_language   varchar(16),
    -- True when the original already was in the target language (translated_text = original).
    unchanged         boolean NOT NULL DEFAULT false,
    model_config_id   uuid REFERENCES model_configs(id) ON DELETE SET NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (message_id, target_language)
);
