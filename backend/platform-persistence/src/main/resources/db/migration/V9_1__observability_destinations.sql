-- Per-project OTLP trace destinations (OpenInference spans). See backend/CLAUDE.md "Observability".
-- Header values (vendor auth) are AES-256-GCM encrypted by platform-application's AesGcmCipher
-- (base64) and never returned by the API: headers = {"<Header-Name>": "<base64 ciphertext>"}.
CREATE TABLE observability_destinations (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id       uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name             varchar(128) NOT NULL,
    preset           varchar(64) NOT NULL,
    endpoint         text NOT NULL,
    protocol         varchar(32) NOT NULL DEFAULT 'http/protobuf',
    headers          jsonb NOT NULL DEFAULT '{}'::jsonb,
    enabled          boolean NOT NULL DEFAULT true,
    capture_content  boolean NOT NULL DEFAULT true,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_observability_destinations_project_name UNIQUE (project_id, name)
);

CREATE INDEX idx_observability_destinations_enabled ON observability_destinations(project_id) WHERE enabled;
