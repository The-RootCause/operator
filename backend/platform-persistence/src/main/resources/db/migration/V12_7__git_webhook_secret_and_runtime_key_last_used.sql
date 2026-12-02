-- =====================================================================================
-- Per-project secret for inbound Gitea/GitLab push webhooks.
--
-- projects.git_webhook_secret   base64(iv || AES-256-GCM ciphertext) under the platform key
--                               (AesGcmCipher, same format as environment_variables secrets).
--                               Generated when a GITEA/GITLAB project is connected and the hook is
--                               auto-registered (GitWebhookRegistrationService). Gitea signs each
--                               delivery with it (X-Gitea-Signature HMAC-SHA256); GitLab sends it
--                               back verbatim (X-Gitlab-Token). Encrypted, not hashed, because the
--                               HMAC has to be recomputed. NULL for GitHub (the GitHub App owns its
--                               webhook secret) and for gitless projects.
-- =====================================================================================

ALTER TABLE projects
    ADD COLUMN git_webhook_secret text;

-- =====================================================================================
-- Last successful authentication per runtime API key, shown on the project Integrations page.
--
-- runtime_api_keys.last_used_at   set by RuntimeApiKeyUsageTracker when a key authenticates
--                                 (/state/**, /v4/sessions, Socket.IO client.start). Throttled to
--                                 at most one write per key per minute, so it is accurate to the
--                                 minute, not the request. NULL = never used.
-- =====================================================================================

ALTER TABLE runtime_api_keys ADD COLUMN last_used_at timestamptz;
