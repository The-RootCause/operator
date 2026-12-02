package com.platform.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * An agent definition, materialized in Postgres as a queryable index of the git-tracked
 * {@code agents/<slug>/agent.yaml} file. {@code spec} carries the full parsed YAML for fast
 * LangChain4j assembly; {@code parentAgentId} is a display hint derived from
 * {@code agent_subagent_edges} (the first parent found; null for top-level agents), never stored.
 *
 * <p>{@code sharedInstructionsText} / {@code guardrailsText} are prompt layers inherited down the
 * delegate/transfer chain (see {@code SystemPromptComposer}); {@code runtime} is the canonical JSON of
 * the agent's {@code runtime:} block ({@code platform-langchain4j}'s {@code AgentRuntimeOptions}),
 * {@code null} when unset.
 */
public record Agent(
        UUID id,
        UUID environmentId,
        String slug,
        String filePath,
        String name,
        String description,
        String instructionsText,
        String sharedInstructionsText,
        String guardrailsText,
        UUID modelConfigId,
        UUID parentAgentId,
        JsonNode spec,
        JsonNode runtime,
        String sourceCommitSha,
        String sourceBlobSha,
        SyncStatus syncStatus,
        Instant createdAt,
        Instant updatedAt,
        /* URL of the open pull request proposing a change to this agent; null when none. */
        String pendingPrUrl
) {
}
