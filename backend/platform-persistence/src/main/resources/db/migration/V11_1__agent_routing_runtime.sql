-- Agent routing & runtime options (docs/agent-routing.md).
--
-- agents: shared prompt layers inherited down the delegate/transfer chain (composed by
-- SystemPromptComposer) and the validated `runtime:` block of agent.yaml (AgentRuntimeOptions).
-- NULL runtime_options = no runtime block (the agent behaves exactly as before).
ALTER TABLE agents ADD COLUMN shared_instructions_text text;
ALTER TABLE agents ADD COLUMN guardrails_text text;
ALTER TABLE agents ADD COLUMN runtime_options jsonb;

-- A subagent edge is either DELEGATE (the child runs as a tool and returns its output to the
-- parent, the behaviour every existing edge keeps) or TRANSFER (the child becomes the
-- conversation's active agent until it calls return_to_caller).
ALTER TABLE agent_subagent_edges ADD COLUMN mode varchar(16) NOT NULL DEFAULT 'DELEGATE';
ALTER TABLE agent_subagent_edges ADD CONSTRAINT ck_agent_subagent_edges_mode CHECK (mode IN ('DELEGATE', 'TRANSFER'));

-- Stack of transferred-to agents, bottom first: [{"agentId", "reason", "fromAgentId", "at"}].
-- NULL / [] = the conversation's own (root) agent is active.
ALTER TABLE conversations ADD COLUMN active_agent_stack jsonb;
