package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;
import java.util.UUID;

/**
 * {@code runtime.retrieval}: agent-level knowledge-base retrieval options (docs/retrieval.md "Agent
 * runtime options"). Every key is optional; an absent key means "the knowledge base decides".
 *
 * <pre>
 * retrieval:
 *   queryTransform:              # contextual rewrite of follow-ups into a standalone search query
 *     enabled: true
 *     modelConfig: 6f1c2a4e-…    # optional chat model config id; omitted = the project's utility model
 *     historyTurns: 3            # optional, 1..20 (default 3)
 *   minRelevance: 0.3            # 0..1, normalised pre-fusion floor
 *   weakHitThreshold: 0.5        # 0..1
 *   llmRerankModelConfigId: 9a…  # chat model config id: LLM listwise re-ranker for every linked KB
 * </pre>
 *
 * Precedence for {@code minRelevance}, {@code weakHitThreshold} and the re-ranker: agent KB grant override
 * &gt; agent runtime &gt; knowledge base.
 */
public record RetrievalRuntimeOptions(QueryTransform queryTransform, Double minRelevance, Double weakHitThreshold,
                                      UUID llmRerankModelConfigId) {

    private static final Set<String> KEYS = Set.of("queryTransform", "minRelevance", "weakHitThreshold",
            "llmRerankModelConfigId");

    /** {@code queryTransform}: {@code enabled}, optional {@code modelConfig} and {@code historyTurns}. */
    public record QueryTransform(boolean enabled, UUID modelConfig, Integer historyTurns) {

        private static final Set<String> KEYS = Set.of("enabled", "modelConfig", "historyTurns");
        public static final int MAX_HISTORY_TURNS = 20;

        static QueryTransform parse(JsonNode node, String path) {
            if (node.isBoolean()) {
                return new QueryTransform(node.booleanValue(), null, null);
            }
            if (!node.isObject()) {
                throw new RuntimeOptionsException(path, "must be an object {enabled, modelConfig?, historyTurns?}");
            }
            DirectToolOptions.rejectUnknown(node, KEYS, path);
            JsonNode enabled = node.get("enabled");
            if (enabled == null || !enabled.isBoolean()) {
                throw new RuntimeOptionsException(path + ".enabled", "must be true or false");
            }
            UUID model = uuidOrNull(node.get("modelConfig"), path + ".modelConfig");
            JsonNode turns = node.get("historyTurns");
            Integer historyTurns = null;
            if (turns != null && !turns.isNull()) {
                if (!turns.isIntegralNumber() || turns.asInt() < 1 || turns.asInt() > MAX_HISTORY_TURNS) {
                    throw new RuntimeOptionsException(path + ".historyTurns",
                            "must be a whole number from 1 to " + MAX_HISTORY_TURNS);
                }
                historyTurns = turns.asInt();
            }
            return new QueryTransform(enabled.booleanValue(), model, historyTurns);
        }

        JsonNode toJson() {
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            out.put("enabled", enabled);
            if (historyTurns != null) {
                out.put("historyTurns", historyTurns);
            }
            if (modelConfig != null) {
                out.put("modelConfig", modelConfig.toString());
            }
            return out;
        }
    }

    static Object parse(JsonNode node, String path) {
        if (!node.isObject()) {
            throw new RuntimeOptionsException(path,
                    "must be an object with queryTransform, minRelevance, weakHitThreshold or llmRerankModelConfigId");
        }
        DirectToolOptions.rejectUnknown(node, KEYS, path);
        JsonNode qt = node.get("queryTransform");
        QueryTransform queryTransform = qt == null || qt.isNull() ? null : QueryTransform.parse(qt, path + ".queryTransform");
        return new RetrievalRuntimeOptions(queryTransform,
                score(node.get("minRelevance"), path + ".minRelevance"),
                score(node.get("weakHitThreshold"), path + ".weakHitThreshold"),
                uuidOrNull(node.get("llmRerankModelConfigId"), path + ".llmRerankModelConfigId"));
    }

    /** {@code null} when nothing is set (so {@code retrieval: {}} is dropped from the canonical JSON). */
    JsonNode toJson() {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        if (llmRerankModelConfigId != null) {
            out.put("llmRerankModelConfigId", llmRerankModelConfigId.toString());
        }
        if (minRelevance != null) {
            out.put("minRelevance", minRelevance);
        }
        if (queryTransform != null) {
            out.set("queryTransform", queryTransform.toJson());
        }
        if (weakHitThreshold != null) {
            out.put("weakHitThreshold", weakHitThreshold);
        }
        return out.isEmpty() ? null : out;
    }

    /** True when the contextual query rewrite is switched on. */
    public boolean queryTransformEnabled() {
        return queryTransform != null && queryTransform.enabled();
    }

    private static Double score(JsonNode node, String path) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isNumber() || node.asDouble() < 0 || node.asDouble() > 1) {
            throw new RuntimeOptionsException(path, "must be a number from 0 to 1");
        }
        return node.asDouble();
    }

    private static UUID uuidOrNull(JsonNode node, String path) {
        if (node == null || node.isNull() || (node.isTextual() && node.asText().isBlank())) {
            return null;
        }
        if (!node.isTextual()) {
            throw new RuntimeOptionsException(path, "must be a model config id (UUID)");
        }
        try {
            return UUID.fromString(node.asText().trim());
        } catch (IllegalArgumentException e) {
            throw new RuntimeOptionsException(path, "must be a model config id (UUID)");
        }
    }
}
