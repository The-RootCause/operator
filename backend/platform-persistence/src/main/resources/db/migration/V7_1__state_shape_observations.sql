-- Schema detection for repeated initialization shapes (StateShapeObservationService).
--
-- Every caller-supplied state payload (start endpoints' `state`, Voiceflow interact
-- `state.variables`, the runtime transcript state API, PATCH /api/v1/conversations/{id}/state) is
-- observed asynchronously, off the request path: per (environment, key) we keep the JSON types seen
-- (`type_counts`, e.g. {"string": 5, "null": 1}; `inferred_type` is their canonical '|'-joined
-- union), a compact merged JSON-schema-ish `shape` for object/array values
-- ({"type", "seen", "properties": {...}, "items": {...}} with per-field `seen` counts, so optional
-- vs always-present fields can be told apart), counts/timestamps, the sources that sent it, and up
-- to 3 redacted/truncated example values (none at all for secret-looking keys: `redacted`).
-- Keys seen >= platform.state.schema-detection.min-occurrences times surface as suggested
-- state-variable declarations (GET .../state-variables/suggestions) unless declared or dismissed.
-- A runtime index, never a source of truth: safe to truncate.
CREATE TABLE state_shape_observations (
    environment_id  uuid         NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    key             varchar(128) NOT NULL,
    inferred_type   varchar(100) NOT NULL DEFAULT '',
    type_counts     jsonb        NOT NULL DEFAULT '{}'::jsonb,
    shape           jsonb,
    occurrences     bigint       NOT NULL DEFAULT 0,
    sources         jsonb        NOT NULL DEFAULT '[]'::jsonb,
    examples        jsonb        NOT NULL DEFAULT '[]'::jsonb,
    redacted        boolean      NOT NULL DEFAULT false,
    first_seen_at   timestamptz  NOT NULL DEFAULT now(),
    last_seen_at    timestamptz  NOT NULL DEFAULT now(),
    dismissed_at    timestamptz,
    dismissed_by    text,
    PRIMARY KEY (environment_id, key)
);

-- Denominator for a key's presence ratio: how many non-empty state payloads were observed in the
-- environment (all sources).
CREATE TABLE state_shape_environment_stats (
    environment_id  uuid        PRIMARY KEY REFERENCES environments(id) ON DELETE CASCADE,
    observations    bigint      NOT NULL DEFAULT 0,
    updated_at      timestamptz NOT NULL DEFAULT now()
);
