-- Functions: turn.started / conversation.started triggers (docs/functions.md "Conversation hooks").
--
-- turn.started runs once per user turn, so it can't be idempotent per (function, conversation,
-- trigger) like the other lifecycle triggers: exclude it from the lifecycle idempotency index.
-- conversation.started stays in it (one run per function per conversation).
DROP INDEX IF EXISTS uq_function_runs_lifecycle;
CREATE UNIQUE INDEX uq_function_runs_lifecycle
    ON function_runs (function_id, conversation_id, trigger)
    WHERE trigger NOT IN ('manual', 'turn.started');
