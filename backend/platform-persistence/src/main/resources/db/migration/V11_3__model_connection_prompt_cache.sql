-- =====================================================================================
-- Prompt caching per language-model connection (docs/prompt-caching.md).
--
-- model_connections.prompt_cache   the connection's limits.promptCache setting:
--                                  {"enabled": true, "ttl": "5m" | "1h"}. NULL = off (the default,
--                                  and the value of every existing row).
--
-- Like the other connection limits it is materialized onto each enabled model's
-- model_configs.params (params.promptCache) by ModelConnectionService on save, and only while it is
-- on, so models of a connection without caching keep exactly the params (and requests) they had.
-- =====================================================================================

ALTER TABLE model_connections
    ADD COLUMN prompt_cache jsonb;
