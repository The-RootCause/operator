package com.platform.application.conversation;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the "tool calls history" table — see {@link ToolCallHistoryQueryService}'s javadoc for
 * how {@code success} is derived and what's deliberately out of scope.
 */
public record ToolCallHistoryEntry(
        UUID traceId,
        UUID conversationId,
        UUID agentId,
        String agentSlug,
        String agentName,
        String toolName,
        JsonNode arguments,
        JsonNode result,
        boolean success,
        Integer latencyMs,
        Instant startedAt) {
}
