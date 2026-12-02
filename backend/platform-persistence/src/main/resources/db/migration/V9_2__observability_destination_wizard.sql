-- Observability destination wizard (docs/integrations-contract.md §6). V9_1 is frozen; this adds:
--   settings        the preset's non-secret field values plus "region" ({"parent": "support-bot", "region": "eu"});
--                   secret field values live only in the encrypted headers they build.
--   environment_ids the environments whose spans are exported (uuid strings); [] = every environment.
--   last_test_*     outcome of the last test (a saved-destination test, or a save that presented a passing run).
ALTER TABLE observability_destinations
    ADD COLUMN settings              jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN environment_ids       jsonb NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN last_test_status      varchar(16),
    ADD COLUMN last_test_at          timestamptz,
    ADD COLUMN last_test_http_status int,
    ADD COLUMN last_test_message     text;
