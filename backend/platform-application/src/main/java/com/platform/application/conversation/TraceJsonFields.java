package com.platform.application.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Small, shared {@code agent_execution_traces.input}/{@code .output} field-extraction helpers —
 * extracted out of {@link ConversationService} (which used to own these inline) so {@link
 * ToolCallHistoryQueryService} reads the exact same trace shape the same way, rather than a second,
 * independently-maintained copy drifting from it over time.
 */
final class TraceJsonFields {

    private TraceJsonFields() {
    }

    static String textField(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        return node.get(field).asText();
    }

    static JsonNode fieldOrNull(JsonNode node, String field) {
        return node != null && node.hasNonNull(field) ? node.get(field) : null;
    }

    /**
     * Several trace fields are persisted as a JSON-text {@code String} nested inside the
     * {@code input}/{@code output} jsonb column (e.g. {@code ToolExecutionRequest#arguments()}'s raw
     * JSON, or a tool's raw string result) rather than as a nested JSON object — see
     * {@code TurnPersistence.saveToolSpan}. Re-parse those into real JSON where possible; fall back to the
     * original node untouched if it isn't textual or isn't valid JSON.
     */
    static JsonNode reparse(ObjectMapper objectMapper, JsonNode node) {
        if (node == null || !node.isTextual()) {
            return node;
        }
        String text = node.asText();
        if (text == null || text.isBlank()) {
            return node;
        }
        try {
            return objectMapper.readTree(text);
        } catch (Exception e) {
            return node;
        }
    }
}
