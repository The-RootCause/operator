package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.integration.RetrievalSettings;
import com.platform.langchain4j.retrieval.KeywordSearch;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Effective retrieval settings + validation/normalization + kb.yaml mapping for the KB
 * {@code retrieval_config} and agent-grant {@code retrieval_override} JSON (pure, no Spring).
 *
 * <p><b>Resolution order</b> (contract v2 §4): agent override → KB setting → reranker connection
 * defaults → platform defaults.
 * <ul>
 *   <li>{@code topK}: override.topK → kb.topK → kb.chunking.maxResults (pre-existing knob) → 5</li>
 *   <li>{@code minScore}: kb.minScore → kb.chunking.minScore → 0.6 (pre-existing default)</li>
 *   <li>{@code rerankerId}: override.rerankerId ({@code "none"} = explicitly off) → kb.rerankerId → none</li>
 *   <li>{@code rerankCandidates}: kb → reranker.candidates → 50 (never below the kept count)</li>
 *   <li>{@code rerankKeepTop}: override.rerankKeepTop → kb → reranker.keepTop → 5</li>
 *   <li>{@code rerankMinScore}: kb → reranker.minScore → none</li>
 *   <li>{@code mode}: kb.mode ({@code vector} | {@code hybrid}) → {@code vector}</li>
 *   <li>{@code minRelevance}: override.minRelevance → kb.minRelevance → none (normalised pre-fusion
 *       relevance floor, 0..1 — see docs/retrieval.md)</li>
 *   <li>{@code llmRerankModelConfigId}: kb → none; an override {@code rerankerId: "none"} turns it off too.
 *       Its candidate pool defaults to {@value RetrievalSettings#DEFAULT_LLM_RERANK_CANDIDATES}.</li>
 *   <li>{@code keywordLanguage}: kb → {@code simple}</li>
 *   <li>{@code weakHitThreshold}: override.weakHitThreshold → kb.weakHitThreshold → 0.5</li>
 * </ul>
 * A KB may name a re-ranker connection or an LLM re-ranker, not both.
 */
public final class RetrievalSettingsResolver {

    public static final String NONE = "none";
    static final int MAX_COUNT = 200;
    private static final Set<String> KB_KEYS = Set.of("topK", "minScore", "rerankerId", "rerankCandidates", "rerankKeepTop", "rerankMinScore",
            "mode", "minRelevance", "llmRerankModelConfigId", "keywordLanguage", "weakHitThreshold");
    private static final Set<String> OVERRIDE_KEYS = Set.of("topK", "rerankerId", "rerankKeepTop", "minRelevance", "weakHitThreshold");

    /** A reranker connection's own defaults (candidates / keepTop / minScore). */
    public record RerankerDefaults(int candidates, int keepTop, Double minScore) {
    }

    private RetrievalSettingsResolver() {
    }

    /** {@code rerankerDefaults} resolves the chosen reranker's defaults (may return null). */
    public static RetrievalSettings resolve(JsonNode kbRetrieval, JsonNode kbChunking, JsonNode agentOverride,
                                            Function<UUID, RerankerDefaults> rerankerDefaults) {
        int topK = firstInt(RetrievalSettings.DEFAULT_TOP_K, at(agentOverride, "topK"), at(kbRetrieval, "topK"), at(kbChunking, "maxResults"));
        double minScore = firstDouble(RetrievalSettings.DEFAULT_MIN_SCORE, at(kbRetrieval, "minScore"), at(kbChunking, "minScore"));
        UUID rerankerId;
        UUID llmRerank = at(kbRetrieval, "llmRerankModelConfigId") == null ? null
                : uuidOrNull(at(kbRetrieval, "llmRerankModelConfigId").asText());
        JsonNode overrideReranker = at(agentOverride, "rerankerId");
        if (overrideReranker != null) {
            boolean off = NONE.equalsIgnoreCase(overrideReranker.asText());
            rerankerId = off ? null : uuidOrNull(overrideReranker.asText());
            if (off || rerankerId != null) {
                llmRerank = null; // "none" disables every re-ranker; a connection override replaces the LLM one
            }
        } else {
            JsonNode kbReranker = at(kbRetrieval, "rerankerId");
            rerankerId = kbReranker == null ? null : uuidOrNull(kbReranker.asText());
        }
        RerankerDefaults defaults = rerankerId == null || rerankerDefaults == null ? null : rerankerDefaults.apply(rerankerId);
        int keepTop = firstInt(defaults == null ? RetrievalSettings.DEFAULT_RERANK_KEEP_TOP : defaults.keepTop(),
                at(agentOverride, "rerankKeepTop"), at(kbRetrieval, "rerankKeepTop"));
        int defaultCandidates = defaults != null ? defaults.candidates()
                : rerankerId == null && llmRerank != null ? RetrievalSettings.DEFAULT_LLM_RERANK_CANDIDATES
                : RetrievalSettings.DEFAULT_RERANK_CANDIDATES;
        int candidates = firstInt(defaultCandidates, at(kbRetrieval, "rerankCandidates"));
        candidates = Math.max(candidates, keepTop);
        JsonNode rerankMin = at(kbRetrieval, "rerankMinScore");
        Double rerankMinScore = rerankMin != null ? Double.valueOf(rerankMin.asDouble()) : defaults == null ? null : defaults.minScore();
        JsonNode mode = at(kbRetrieval, "mode");
        JsonNode minRelevanceNode = at(agentOverride, "minRelevance") != null ? at(agentOverride, "minRelevance") : at(kbRetrieval, "minRelevance");
        Double minRelevance = minRelevanceNode != null && minRelevanceNode.isNumber() ? minRelevanceNode.asDouble() : null;
        JsonNode language = at(kbRetrieval, "keywordLanguage");
        JsonNode weakNode = at(agentOverride, "weakHitThreshold") != null ? at(agentOverride, "weakHitThreshold") : at(kbRetrieval, "weakHitThreshold");
        double weakHitThreshold = weakNode != null && weakNode.isNumber() ? weakNode.asDouble() : RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD;
        return new RetrievalSettings(topK, minScore, rerankerId, candidates, keepTop, rerankMinScore,
                mode == null ? null : mode.asText(), minRelevance, rerankerId == null ? llmRerank : null,
                language == null ? null : language.asText(), weakHitThreshold);
    }

    /**
     * The KB's retrieval config with the agent's {@code runtime.retrieval} values laid on top
     * (docs/retrieval.md "Agent runtime options"), so the usual {@link #resolve} then gives
     * <b>agent grant override &gt; agent runtime &gt; KB</b>: {@code minRelevance} and
     * {@code weakHitThreshold} replace the KB's; {@code llmRerankModelConfigId} replaces the KB's
     * re-ranker (connection or LLM). A grant {@code rerankerId} ({@code "none"} or a connection) still
     * wins over it. All-null runtime values return {@code kbRetrieval} unchanged.
     */
    public static JsonNode withAgentRuntime(JsonNode kbRetrieval, Double minRelevance, Double weakHitThreshold,
                                            UUID llmRerankModelConfigId) {
        if (minRelevance == null && weakHitThreshold == null && llmRerankModelConfigId == null) {
            return kbRetrieval;
        }
        ObjectNode out = kbRetrieval != null && kbRetrieval.isObject()
                ? ((ObjectNode) kbRetrieval).deepCopy() : JsonNodeFactory.instance.objectNode();
        if (minRelevance != null) {
            out.put("minRelevance", minRelevance);
        }
        if (weakHitThreshold != null) {
            out.put("weakHitThreshold", weakHitThreshold);
        }
        if (llmRerankModelConfigId != null) {
            out.remove("rerankerId");
            out.remove("rerankCandidates"); // the connection's pool size: the LLM re-ranker has its own default
            out.put("llmRerankModelConfigId", llmRerankModelConfigId.toString());
        }
        return out;
    }

    public static RetrievalSettings resolve(JsonNode kbRetrieval, JsonNode kbChunking, JsonNode agentOverride) {
        return resolve(kbRetrieval, kbChunking, agentOverride, null);
    }

    /** Validates/normalizes a KB {@code retrieval} object from the API; null for empty (= all defaults). */
    public static ObjectNode normalizeKbRetrieval(JsonNode input, Predicate<UUID> rerankerExists) {
        return normalizeKbRetrieval(input, rerankerExists, id -> false);
    }

    /**
     * Same, with {@code chatModelExists} validating {@code llmRerankModelConfigId} (a chat-capable
     * model config of the KB's project).
     */
    public static ObjectNode normalizeKbRetrieval(JsonNode input, Predicate<UUID> rerankerExists, Predicate<UUID> chatModelExists) {
        if (input == null || input.isNull()) {
            return null;
        }
        if (!input.isObject()) {
            throw new IllegalArgumentException("retrieval must be an object");
        }
        input.fieldNames().forEachRemaining(name -> {
            if (!KB_KEYS.contains(name)) {
                throw new IllegalArgumentException("Unknown retrieval setting '" + name + "'");
            }
        });
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        putInt(out, input, "topK");
        putScore(out, input, "minScore");
        putInt(out, input, "rerankCandidates");
        putInt(out, input, "rerankKeepTop");
        putScore(out, input, "rerankMinScore");
        putScore(out, input, "minRelevance");
        putScore(out, input, "weakHitThreshold");
        JsonNode reranker = input.get("rerankerId");
        if (reranker != null && !reranker.isNull() && !reranker.asText().isBlank()) {
            UUID id = requireUuid(reranker.asText(), "retrieval.rerankerId");
            if (!rerankerExists.test(id)) {
                throw new IllegalArgumentException("retrieval.rerankerId does not reference a reranker in this project");
            }
            out.put("rerankerId", id.toString());
        }
        JsonNode llm = input.get("llmRerankModelConfigId");
        if (llm != null && !llm.isNull() && !llm.asText().isBlank()) {
            UUID id = requireUuid(llm.asText(), "retrieval.llmRerankModelConfigId");
            if (!chatModelExists.test(id)) {
                throw new IllegalArgumentException("retrieval.llmRerankModelConfigId does not reference a chat model of this project");
            }
            if (out.has("rerankerId")) {
                throw new IllegalArgumentException("retrieval: choose either a reranker (rerankerId) or an LLM re-ranker (llmRerankModelConfigId), not both");
            }
            out.put("llmRerankModelConfigId", id.toString());
        }
        JsonNode mode = input.get("mode");
        if (mode != null && !mode.isNull() && !mode.asText().isBlank()) {
            String m = mode.asText().trim().toLowerCase(Locale.ROOT);
            if (!RetrievalSettings.MODE_VECTOR.equals(m) && !RetrievalSettings.MODE_HYBRID.equals(m)) {
                throw new IllegalArgumentException("retrieval.mode must be \"vector\" or \"hybrid\"");
            }
            if (RetrievalSettings.MODE_HYBRID.equals(m)) {
                out.put("mode", m); // vector is the default: not stored
            }
        }
        JsonNode language = input.get("keywordLanguage");
        if (language != null && !language.isNull() && !language.asText().isBlank()) {
            String l = language.asText().trim().toLowerCase(Locale.ROOT);
            if (!KeywordSearch.LANGUAGES.contains(l)) {
                throw new IllegalArgumentException("retrieval.keywordLanguage must be a Postgres text-search configuration such as \"simple\" or \"english\"");
            }
            if (!RetrievalSettings.DEFAULT_KEYWORD_LANGUAGE.equals(l)) {
                out.put("keywordLanguage", l);
            }
        }
        if (out.has("rerankCandidates") && out.has("rerankKeepTop")
                && out.get("rerankKeepTop").asInt() > out.get("rerankCandidates").asInt()) {
            throw new IllegalArgumentException("retrieval.rerankKeepTop must be ≤ rerankCandidates");
        }
        return out.isEmpty() ? null : out;
    }

    /** Validates an agent grant {@code retrievalOverride}: {@code {topK?, rerankerId? (uuid | "none"), rerankKeepTop?, minRelevance?, weakHitThreshold?}}. */
    public static ObjectNode normalizeAgentOverride(JsonNode input, Predicate<UUID> rerankerExists) {
        if (input == null || input.isNull()) {
            return null;
        }
        if (!input.isObject()) {
            throw new IllegalArgumentException("retrievalOverride must be an object");
        }
        input.fieldNames().forEachRemaining(name -> {
            if (!OVERRIDE_KEYS.contains(name)) {
                throw new IllegalArgumentException("Unknown retrievalOverride setting '" + name + "'");
            }
        });
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        putInt(out, input, "topK");
        putInt(out, input, "rerankKeepTop");
        putScore(out, input, "minRelevance");
        putScore(out, input, "weakHitThreshold");
        JsonNode reranker = input.get("rerankerId");
        if (reranker != null && !reranker.isNull() && !reranker.asText().isBlank()) {
            if (NONE.equalsIgnoreCase(reranker.asText())) {
                out.put("rerankerId", NONE);
            } else {
                UUID id = requireUuid(reranker.asText(), "retrievalOverride.rerankerId");
                if (!rerankerExists.test(id)) {
                    throw new IllegalArgumentException("retrievalOverride.rerankerId does not reference a reranker in this project");
                }
                out.put("rerankerId", id.toString());
            }
        }
        return out.isEmpty() ? null : out;
    }

    // ------------------------------------------------------------------ agent.yaml link `retrieval_override:`

    /**
     * Agent KB-link override (DB JSON) → agent.yaml map (snake_case; {@code rerankerId} → {@code
     * reranker: <slug>} or {@code none}). Empty when nothing is set.
     */
    public static Map<String, Object> overrideToYaml(JsonNode override, Function<UUID, String> rerankerSlug) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (override == null || !override.isObject()) {
            return out;
        }
        if (override.hasNonNull("topK")) {
            out.put("top_k", override.get("topK").asInt());
        }
        if (override.hasNonNull("rerankerId")) {
            String raw = override.get("rerankerId").asText();
            if (NONE.equalsIgnoreCase(raw)) {
                out.put("reranker", NONE);
            } else {
                UUID id = uuidOrNull(raw);
                String slug = id == null ? null : rerankerSlug.apply(id);
                if (slug != null) {
                    out.put("reranker", slug);
                }
            }
        }
        if (override.hasNonNull("rerankKeepTop")) {
            out.put("rerank_keep_top", override.get("rerankKeepTop").asInt());
        }
        if (override.hasNonNull("minRelevance")) {
            out.put("min_relevance", override.get("minRelevance").asDouble());
        }
        if (override.hasNonNull("weakHitThreshold")) {
            out.put("weak_hit_threshold", override.get("weakHitThreshold").asDouble());
        }
        return out;
    }

    /**
     * agent.yaml link {@code retrieval_override:} → DB JSON (accepts snake_case and camelCase keys).
     * An unknown reranker slug is dropped and reported via {@code unresolved}; a UUID is accepted
     * as-is (legacy hand-written files). Null when nothing is set.
     */
    public static ObjectNode overrideFromYaml(Map<String, Object> yaml, Function<String, UUID> rerankerIdForSlug,
                                              Consumer<String> unresolved) {
        if (yaml == null || yaml.isEmpty()) {
            return null;
        }
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        if (first(yaml, "top_k", "topK") instanceof Number n) {
            out.put("topK", n.intValue());
        }
        Object reranker = first(yaml, "reranker", "rerankerId");
        if (reranker != null && !String.valueOf(reranker).isBlank()) {
            String ref = String.valueOf(reranker).trim();
            UUID asId = uuidOrNull(ref);
            if (NONE.equalsIgnoreCase(ref)) {
                out.put("rerankerId", NONE);
            } else if (asId != null) {
                out.put("rerankerId", asId.toString());
            } else {
                UUID id = rerankerIdForSlug.apply(ref);
                if (id != null) {
                    out.put("rerankerId", id.toString());
                } else {
                    unresolved.accept(ref);
                }
            }
        }
        if (first(yaml, "rerank_keep_top", "rerankKeepTop") instanceof Number n) {
            out.put("rerankKeepTop", n.intValue());
        }
        if (first(yaml, "min_relevance", "minRelevance") instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() <= 1) {
            out.put("minRelevance", n.doubleValue());
        }
        if (first(yaml, "weak_hit_threshold", "weakHitThreshold") instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() <= 1) {
            out.put("weakHitThreshold", n.doubleValue());
        }
        return out.isEmpty() ? null : out;
    }

    private static Object first(Map<String, Object> map, String snake, String camel) {
        return map.containsKey(snake) ? map.get(snake) : map.get(camel);
    }

    // ------------------------------------------------------------------ kb.yaml `retrieval:` block

    /** DB JSON → kb.yaml map, with the LLM re-rank model written as its raw id. */
    public static Map<String, Object> toYaml(JsonNode retrieval, Function<UUID, String> rerankerSlug) {
        return toYaml(retrieval, rerankerSlug, UUID::toString);
    }

    /**
     * DB JSON → kb.yaml map (snake_case; {@code rerankerId} → {@code reranker: <slug>},
     * {@code llmRerankModelConfigId} → {@code llm_rerank_model: modelRef(id)} — a model config slug).
     * Empty when nothing set.
     */
    public static Map<String, Object> toYaml(JsonNode retrieval, Function<UUID, String> rerankerSlug, Function<UUID, String> modelRef) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (retrieval == null || !retrieval.isObject()) {
            return out;
        }
        if (retrieval.hasNonNull("topK")) {
            out.put("top_k", retrieval.get("topK").asInt());
        }
        if (retrieval.hasNonNull("minScore")) {
            out.put("min_score", retrieval.get("minScore").asDouble());
        }
        if (retrieval.hasNonNull("rerankerId")) {
            UUID id = uuidOrNull(retrieval.get("rerankerId").asText());
            String slug = id == null ? null : rerankerSlug.apply(id);
            if (slug != null) {
                out.put("reranker", slug);
            }
        }
        if (retrieval.hasNonNull("rerankCandidates")) {
            out.put("rerank_candidates", retrieval.get("rerankCandidates").asInt());
        }
        if (retrieval.hasNonNull("rerankKeepTop")) {
            out.put("rerank_keep_top", retrieval.get("rerankKeepTop").asInt());
        }
        if (retrieval.hasNonNull("rerankMinScore")) {
            out.put("rerank_min_score", retrieval.get("rerankMinScore").asDouble());
        }
        if (retrieval.hasNonNull("mode")) {
            out.put("mode", retrieval.get("mode").asText());
        }
        if (retrieval.hasNonNull("minRelevance")) {
            out.put("min_relevance", retrieval.get("minRelevance").asDouble());
        }
        if (retrieval.hasNonNull("llmRerankModelConfigId")) {
            // A model config reference, the same form agent.yaml's `model` uses (slug).
            String raw = retrieval.get("llmRerankModelConfigId").asText();
            UUID id = uuidOrNull(raw);
            out.put("llm_rerank_model", id == null ? raw : modelRef.apply(id));
        }
        if (retrieval.hasNonNull("keywordLanguage")) {
            out.put("keyword_language", retrieval.get("keywordLanguage").asText());
        }
        if (retrieval.hasNonNull("weakHitThreshold")) {
            out.put("weak_hit_threshold", retrieval.get("weakHitThreshold").asDouble());
        }
        return out;
    }

    /** kb.yaml map → DB JSON, accepting only an id for {@code llm_rerank_model}. */
    public static ObjectNode fromYaml(Map<String, Object> yaml, Function<String, UUID> rerankerIdForSlug, Consumer<String> unresolved) {
        return fromYaml(yaml, rerankerIdForSlug, RetrievalSettingsResolver::uuidOrNull, unresolved);
    }

    /**
     * kb.yaml map → DB JSON; an unknown reranker slug is dropped and reported via {@code unresolved}.
     * {@code modelIdForRef} resolves {@code llm_rerank_model} (slug or legacy id) to a model config id.
     */
    public static ObjectNode fromYaml(Map<String, Object> yaml, Function<String, UUID> rerankerIdForSlug,
                                      Function<String, UUID> modelIdForRef, Consumer<String> unresolved) {
        if (yaml == null || yaml.isEmpty()) {
            return null;
        }
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        if (yaml.get("top_k") instanceof Number n) {
            out.put("topK", n.intValue());
        }
        if (yaml.get("min_score") instanceof Number n) {
            out.put("minScore", n.doubleValue());
        }
        Object reranker = yaml.get("reranker");
        if (reranker != null && !String.valueOf(reranker).isBlank()) {
            UUID id = rerankerIdForSlug.apply(String.valueOf(reranker));
            if (id != null) {
                out.put("rerankerId", id.toString());
            } else {
                unresolved.accept(String.valueOf(reranker));
            }
        }
        if (yaml.get("rerank_candidates") instanceof Number n) {
            out.put("rerankCandidates", n.intValue());
        }
        if (yaml.get("rerank_keep_top") instanceof Number n) {
            out.put("rerankKeepTop", n.intValue());
        }
        if (yaml.get("rerank_min_score") instanceof Number n) {
            out.put("rerankMinScore", n.doubleValue());
        }
        if (yaml.get("mode") != null && RetrievalSettings.MODE_HYBRID.equalsIgnoreCase(String.valueOf(yaml.get("mode")).trim())) {
            out.put("mode", RetrievalSettings.MODE_HYBRID);
        }
        if (yaml.get("min_relevance") instanceof Number n) {
            out.put("minRelevance", n.doubleValue());
        }
        if (yaml.get("llm_rerank_model") != null) {
            String ref = String.valueOf(yaml.get("llm_rerank_model")).trim();
            UUID id = modelIdForRef.apply(ref);
            if (id != null) {
                out.put("llmRerankModelConfigId", id.toString());
            } else {
                unresolved.accept(ref);
            }
        }
        if (yaml.get("weak_hit_threshold") instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() <= 1) {
            out.put("weakHitThreshold", n.doubleValue());
        }
        if (yaml.get("keyword_language") != null) {
            String l = String.valueOf(yaml.get("keyword_language")).trim().toLowerCase(Locale.ROOT);
            if (KeywordSearch.LANGUAGES.contains(l)) {
                out.put("keywordLanguage", l);
            }
        }
        return out.isEmpty() ? null : out;
    }

    // ------------------------------------------------------------------ helpers

    private static JsonNode at(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value;
    }

    private static int firstInt(int fallback, JsonNode... candidates) {
        for (JsonNode c : candidates) {
            if (c != null && (c.isNumber() || c.isTextual()) && c.asInt(0) > 0) {
                return c.asInt();
            }
        }
        return fallback;
    }

    private static double firstDouble(double fallback, JsonNode... candidates) {
        for (JsonNode c : candidates) {
            if (c != null && (c.isNumber() || c.isTextual())) {
                return c.asDouble();
            }
        }
        return fallback;
    }

    private static void putInt(ObjectNode out, JsonNode in, String key) {
        JsonNode v = in.get(key);
        if (v == null || v.isNull()) {
            return;
        }
        if (!v.isIntegralNumber()) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
        int i = v.asInt();
        if (i < 1 || i > MAX_COUNT) {
            throw new IllegalArgumentException(key + " must be between 1 and " + MAX_COUNT);
        }
        out.put(key, i);
    }

    private static void putScore(ObjectNode out, JsonNode in, String key) {
        JsonNode v = in.get(key);
        if (v == null || v.isNull()) {
            return;
        }
        if (!v.isNumber()) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        double d = v.asDouble();
        if (d < 0 || d > 1) {
            throw new IllegalArgumentException(key + " must be between 0 and 1");
        }
        out.put(key, d);
    }

    static UUID uuidOrNull(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static UUID requireUuid(String s, String field) {
        UUID id = uuidOrNull(s);
        if (id == null) {
            throw new IllegalArgumentException(field + " must be a UUID or \"none\"");
        }
        return id;
    }
}
