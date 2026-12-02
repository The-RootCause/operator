-- Replay clock pin (docs/system-variables.md). Set only when a conversation is created (native
-- start API `clockOverride`/`clockFrozen`, V3 `state.variables.__clock_override/__clock_frozen`,
-- V4 session creation `variables`); never written afterwards.
--   clock_override: the instant the conversation's clock reads at creation (NULL = wall clock).
--   clock_frozen:   true = the clock stays at clock_override (or created_at when no override);
--                   false = it advances with wall time (override + elapsed since created_at).
ALTER TABLE conversations
    ADD COLUMN clock_override timestamptz,
    ADD COLUMN clock_frozen   boolean NOT NULL DEFAULT false;
