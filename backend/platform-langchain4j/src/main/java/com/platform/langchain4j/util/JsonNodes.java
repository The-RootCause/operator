package com.platform.langchain4j.util;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Small helpers for pulling optional, defaulted scalars out of the {@code JsonNode} config blobs
 * ({@code ModelConfig.params()}, {@code KnowledgeBase.chunkingConfig()}, {@code Tool.implementationBinding()})
 * that flow through this module. Deliberately not a general JSON-Schema/config engine.
 */
public final class JsonNodes {

    private JsonNodes() {
    }

    public static double asDouble(JsonNode node, String field, double defaultValue) {
        if (node == null || !node.hasNonNull(field)) {
            return defaultValue;
        }
        return node.get(field).asDouble(defaultValue);
    }

    public static int asInt(JsonNode node, String field, int defaultValue) {
        if (node == null || !node.hasNonNull(field)) {
            return defaultValue;
        }
        return node.get(field).asInt(defaultValue);
    }

    public static String asText(JsonNode node, String field, String defaultValue) {
        if (node == null || !node.hasNonNull(field)) {
            return defaultValue;
        }
        return node.get(field).asText(defaultValue);
    }
}
