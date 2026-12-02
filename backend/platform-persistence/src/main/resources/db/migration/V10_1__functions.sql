-- Functions (docs/functions.md): small deterministic step pipelines, git-backed like tools.
-- `functions` is the queryable index of functions/<slug>/function.yaml (never the source of
-- truth); `function_runs` records every execution (manual and lifecycle-triggered).
CREATE TABLE functions (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id      uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    slug                text NOT NULL,
    file_path           text NOT NULL,
    name                text,
    description         text,
    -- The whole definition (slug/name/description/params/triggers/startStepId/steps), minus `id`.
    definition          jsonb NOT NULL,
    -- Trigger names (`on`) copied out of the definition for the lifecycle listener's lookup.
    trigger_types       jsonb NOT NULL DEFAULT '[]'::jsonb,
    source_commit_sha   text,
    source_blob_sha     text,
    sync_status         varchar(20) NOT NULL DEFAULT 'CLEAN',
    updated_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (environment_id, slug)
);

CREATE INDEX idx_functions_environment_id ON functions (environment_id);

CREATE TABLE function_runs (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    -- Nullable + SET NULL: run history outlives a deleted function (function_slug keeps the name).
    function_id         uuid REFERENCES functions(id) ON DELETE SET NULL,
    function_slug       text NOT NULL,
    environment_id      uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    conversation_id     uuid REFERENCES conversations(id) ON DELETE SET NULL,
    source_commit_sha   text,
    -- manual | transcript.ended | transcript.timeout | handoff.ended
    trigger             varchar(40) NOT NULL,
    trigger_reason      text,
    params              jsonb NOT NULL DEFAULT '{}'::jsonb,
    -- RUNNING | SUCCEEDED | FAILED | SKIPPED
    status              varchar(20) NOT NULL,
    output              jsonb,
    steps               jsonb NOT NULL DEFAULT '[]'::jsonb,
    error               text,
    started_at          timestamptz NOT NULL DEFAULT now(),
    finished_at         timestamptz,
    -- user id, runtime:<keyPrefix>, or system:<trigger>
    triggered_by        text
);

CREATE INDEX idx_function_runs_function ON function_runs (function_id, started_at DESC);
CREATE INDEX idx_function_runs_conversation ON function_runs (conversation_id, started_at DESC);
CREATE INDEX idx_function_runs_running ON function_runs (status) WHERE status = 'RUNNING';

-- Lifecycle runs are idempotent per (function, conversation, trigger): a second
-- transcript.ended for the same conversation never runs the function twice. Manual runs repeat.
CREATE UNIQUE INDEX uq_function_runs_lifecycle
    ON function_runs (function_id, conversation_id, trigger)
    WHERE trigger <> 'manual';
