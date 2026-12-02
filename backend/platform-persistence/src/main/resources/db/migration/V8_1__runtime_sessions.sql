-- Voiceflow V4 session-first runtime (POST /v4/sessions/..., /v4/interact[/stream]).
-- One row per issued session key. The raw key ("vf_sess_" + 32 random bytes, base62) is shown to
-- the caller exactly once; only its SHA-256 hex digest is stored (same model as runtime_api_keys).
-- At most one live (ended_at IS NULL) session per (project, environment, user): creating a new one
-- ends the previous with end_reason 'replaced' (enforced by the partial unique index below).
CREATE TABLE runtime_sessions (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id       uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    environment_id   uuid NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    conversation_id  uuid NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    user_id          text NOT NULL,
    session_key_hash varchar(64) NOT NULL UNIQUE,
    key_prefix       varchar(16) NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    last_active_at   timestamptz NOT NULL DEFAULT now(),
    -- Sliding expiry: min(created_at + ttl, last_active_at + inactivity timeout).
    expires_at       timestamptz NOT NULL,
    ended_at         timestamptz,
    -- 'end' (explicit end action / payload reason), 'replaced', 'timeout'
    end_reason       text,
    launched         boolean NOT NULL DEFAULT false,
    -- The traffic-split source environment when the session was routed by POST /v4/sessions/{projectID}.
    requested_environment_id uuid REFERENCES environments(id) ON DELETE SET NULL,
    version_id       text
);

CREATE UNIQUE INDEX uq_runtime_sessions_live_user
    ON runtime_sessions (project_id, environment_id, user_id) WHERE ended_at IS NULL;
CREATE INDEX idx_runtime_sessions_live_expiry ON runtime_sessions (expires_at) WHERE ended_at IS NULL;
CREATE INDEX idx_runtime_sessions_conversation ON runtime_sessions (conversation_id);

-- Attachment uploads (POST /v4/interact/upload), stored on local disk under
-- platform.runtime.files.dir/sessions/<session_id>/. `token` is the unguessable (>= 128-bit) path
-- segment of the public URL /v4/files/<token>/<filename>.
CREATE TABLE runtime_files (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id   uuid REFERENCES runtime_sessions(id) ON DELETE SET NULL,
    project_id   uuid NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    token        varchar(64) NOT NULL UNIQUE,
    storage_key  text NOT NULL,
    filename     text NOT NULL,
    mime_type    text NOT NULL,
    size_bytes   bigint NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL
);

CREATE INDEX idx_runtime_files_expiry ON runtime_files (expires_at);
CREATE INDEX idx_runtime_files_session ON runtime_files (session_id);
