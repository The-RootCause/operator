package com.platform.application.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.runtime.RuntimeFileRef;
import com.platform.persistence.jpa.entity.ConversationHandoffEntity;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stateless helpers of the human-handoff package: Voiceflow trace shapes ({@code text},
 * {@code visual}, {@code debug}, {@code live-agent-handoff}), the human-agent and file maps they
 * carry, and small JSON/string utilities.
 */
final class HandoffSupport {

    private HandoffSupport() {
    }

    static Map<String, Object> trace(String type, Map<String, Object> payload) {
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("type", type);
        trace.put("payload", payload);
        return trace;
    }

    static Map<String, Object> textTrace(String message, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("message", message);
        payload.put("ai", false);
        payload.putAll(extra);
        return trace("text", payload);
    }

    static Map<String, Object> debugTrace(String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "handoff");
        payload.put("message", message);
        return trace("debug", payload);
    }

    static String agentName(ConversationHandoffEntity handoff) {
        return handoff.getAgentName() != null ? handoff.getAgentName() : "A human agent";
    }

    /** The human agent as the API, live events and webhooks show it: {@code {id, name, avatarUrl}}. */
    static Map<String, Object> agentMap(ConversationHandoffEntity handoff) {
        Map<String, Object> agent = new LinkedHashMap<>();
        agent.put("id", handoff.getAgentExternalId());
        agent.put("name", handoff.getAgentName());
        agent.put("avatarUrl", handoff.getAgentAvatarUrl());
        return agent;
    }

    /** The human agent in Voiceflow's trace shape: {@code {name, id, imageUrl}}. */
    static Map<String, Object> voiceflowAgent(ConversationHandoffEntity handoff) {
        Map<String, Object> agent = new LinkedHashMap<>();
        agent.put("name", agentName(handoff));
        agent.put("id", handoff.getAgentExternalId());
        agent.put("imageUrl", handoff.getAgentAvatarUrl());
        return agent;
    }

    static Map<String, Object> fileMap(RuntimeFileRef file) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("url", file.url());
        map.put("filename", file.filename());
        map.put("mimeType", file.mimeType());
        map.put("size", file.size());
        return map;
    }

    static RuntimeFileRef fileRef(JsonNode f) {
        Long size = f.path("size").isNumber() ? f.path("size").asLong() : null;
        return new RuntimeFileRef(textOrNull(f.get("url")),
                firstNonBlank(textOrNull(f.get("mimeType")), textOrNull(f.get("contentType")), textOrNull(f.get("type"))),
                firstNonBlank(textOrNull(f.get("filename")), textOrNull(f.get("name"))), size, textOrNull(f.get("s3Key")));
    }

    static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = textOrNull(node.get(field));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() && !node.asText().isBlank() ? node.asText() : null;
    }

    static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
