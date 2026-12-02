-- Voiceflow-V4-compatible custom human handoff (docs/voiceflow-v4-compat.md, part 2 "V4-HANDOFF").
--
-- A project configures a handoff integration: the customer's own human-agent service (base URL +
-- bearer token we send, plus an inbound secret they send back to POST /handoff/webhook/custom).
-- Triggering a handoff (the `live-agent-handoff` V4 action or the built-in `request_human_handoff`
-- agent tool) calls POST {base_url}/conversations and records a conversation_handoffs row; while it
-- is REQUESTED or ACTIVE the AI does not answer and user input is relayed to
-- POST {base_url}/conversations/{id}/messages. Postgres-only runtime state, never git-tracked.

CREATE TABLE handoff_integrations (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id              uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name                    varchar(200) NOT NULL,
    base_url                varchar(2048) NOT NULL,
    -- AES-256-GCM (AesGcmCipher, base64), never returned by the API.
    bearer_token_encrypted  text,
    -- AES-256-GCM (AesGcmCipher, base64). Encrypted rather than hashed so the inbound webhook can
    -- verify an HMAC signature as well as a plain bearer comparison. Shown once (create/rotate).
    inbound_secret_encrypted text NOT NULL,
    inbound_secret_prefix   varchar(16) NOT NULL,
    default_queue_id        varchar(255),
    enabled                 boolean NOT NULL DEFAULT true,
    created_by              text,
    created_at              timestamptz NOT NULL DEFAULT now(),
    updated_at              timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_handoff_integrations_project_name UNIQUE (project_id, name)
);

-- At most one enabled integration per project: it's the one a handoff uses.
CREATE UNIQUE INDEX uq_handoff_integrations_project_enabled ON handoff_integrations(project_id) WHERE enabled;

CREATE TABLE conversation_handoffs (
    id                          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id             uuid NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    integration_id              uuid REFERENCES handoff_integrations(id) ON DELETE SET NULL,
    project_id                  uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    external_conversation_id    varchar(255),
    status                      varchar(20) NOT NULL CHECK (status IN ('REQUESTED', 'ACTIVE', 'ENDED', 'FAILED')),
    trigger_source              varchar(20) NOT NULL, -- ACTION | TOOL
    queue_id                    varchar(255),
    reason                      text,
    summary                     text,
    agent_external_id           varchar(255),
    agent_name                  varchar(255),
    agent_avatar_url            varchar(2048),
    end_reason                  varchar(64),
    last_error                  text,
    requested_at                timestamptz NOT NULL DEFAULT now(),
    started_at                  timestamptz,
    ended_at                    timestamptz
);

CREATE INDEX idx_conversation_handoffs_conversation_id ON conversation_handoffs(conversation_id);
CREATE INDEX idx_conversation_handoffs_external ON conversation_handoffs(integration_id, external_conversation_id);
-- One live (REQUESTED/ACTIVE) handoff per conversation.
CREATE UNIQUE INDEX uq_conversation_handoffs_live ON conversation_handoffs(conversation_id)
    WHERE status IN ('REQUESTED', 'ACTIVE');

-- Timeline markers + recorded failures: requested | started | ended | failed | relay_failed | relayed.
CREATE TABLE conversation_handoff_events (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    handoff_id      uuid NOT NULL REFERENCES conversation_handoffs(id) ON DELETE CASCADE,
    conversation_id uuid NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    kind            varchar(30) NOT NULL,
    detail          jsonb,
    created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_conversation_handoff_events_conversation_id ON conversation_handoff_events(conversation_id);

-- Inbound webhook dedupe by the service's event `id` (per integration).
CREATE TABLE handoff_inbound_events (
    integration_id  uuid NOT NULL REFERENCES handoff_integrations(id) ON DELETE CASCADE,
    event_id        varchar(255) NOT NULL,
    event_type      varchar(64) NOT NULL,
    received_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (integration_id, event_id)
);

-- Per-agent toggle for the built-in `request_human_handoff` tool. Postgres-only (like tool grants'
-- constraints and KB link overrides), copied on environment fork / gitless merge.
ALTER TABLE agents ADD COLUMN allow_human_handoff boolean NOT NULL DEFAULT false;

-- Message-level metadata: `humanAgent` {id, name, avatarUrl} for role = 'human_agent' messages,
-- `attachments` [{url, filename, mimeType, size}] for relayed / received files.
ALTER TABLE conversation_messages ADD COLUMN metadata jsonb;
