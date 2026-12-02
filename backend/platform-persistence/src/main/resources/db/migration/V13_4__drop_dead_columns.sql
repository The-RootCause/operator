-- Dead schema with evidence (refactor freeze window, 2026-12):
--  * agents.parent_agent_id: never written by any code path (agents are created and updated through
--    the git change path and the sync upsert, neither sets it; AgentMapper.toEntity was unused). The
--    API's Agent.parentAgentId is derived from agent_subagent_edges (AgentQueryService), and the
--    legacy gitless snapshot content always hashed it as null. Its index goes with the column.
--  * webhook_inbox: created in V1 for inbound GitHub delivery deduplication but never read or written
--    (deduplication uses webhook_deliveries); its entity and repository had no callers.
ALTER TABLE agents DROP COLUMN IF EXISTS parent_agent_id;
DROP TABLE IF EXISTS webhook_inbox;
