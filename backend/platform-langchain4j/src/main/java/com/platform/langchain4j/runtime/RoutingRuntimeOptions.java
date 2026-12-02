package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

/**
 * {@code runtime.routing}: per-agent options of the hop loop (docs/agent-routing.md).
 *
 * <pre>
 * routing:
 *   hopCapFallbackMessage: "Sorry, I couldn't finish that. Could you rephrase?"
 * </pre>
 *
 * {@code hopCapFallbackMessage}: the reply when the hop cap ends a turn in which no hop produced text.
 * The last hop's agent's value wins, then the conversation's root agent's, then the platform property
 * {@code platform.chat.hop-cap-fallback-message}.
 */
public record RoutingRuntimeOptions(String hopCapFallbackMessage) {

    public static final int MAX_MESSAGE_CHARS = 2000;
    private static final Set<String> KEYS = Set.of("hopCapFallbackMessage");

    static Object parse(JsonNode node, String path) {
        if (!node.isObject()) {
            throw new RuntimeOptionsException(path, "must be an object with hopCapFallbackMessage");
        }
        DirectToolOptions.rejectUnknown(node, KEYS, path);
        JsonNode message = node.get("hopCapFallbackMessage");
        String text = null;
        if (message != null && !message.isNull()) {
            if (!message.isTextual() || message.asText().isBlank()) {
                throw new RuntimeOptionsException(path + ".hopCapFallbackMessage", "must be a non-blank text");
            }
            if (message.asText().length() > MAX_MESSAGE_CHARS) {
                throw new RuntimeOptionsException(path + ".hopCapFallbackMessage",
                        "must be at most " + MAX_MESSAGE_CHARS + " characters");
            }
            text = message.asText();
        }
        return new RoutingRuntimeOptions(text);
    }

    /** {@code null} when nothing is set (so {@code routing: {}} is dropped from the canonical JSON). */
    JsonNode toJson() {
        if (hopCapFallbackMessage == null) {
            return null;
        }
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.put("hopCapFallbackMessage", hopCapFallbackMessage);
        return out;
    }
}
