package com.platform.langchain4j.integration;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads the scores out of a re-ranking API's response, whichever of the common shapes it uses
 * (the custom-endpoint re-ranker accepts all of them):
 * <ul>
 *   <li><b>platform</b>: {@code {"scores": [0.12, 0.94]}} — one score per document, input order</li>
 *   <li><b>Cohere / Jina</b>: {@code {"results": [{"index": 1, "relevance_score": 0.94}, ...]}} — sorted
 *       by score, possibly truncated by {@code top_n}</li>
 *   <li><b>Hugging Face TEI</b> ({@code /rerank}): a top-level array {@code [{"index": 1, "score": 0.94}, ...]}</li>
 * </ul>
 * Indexed shapes are mapped back to input order; a document the API didn't return (top_n) gets the
 * lowest score seen minus one, so it sorts last without breaking a score cut-off's arithmetic.
 * Anything else is an {@link IllegalStateException}.
 */
public final class RerankResponseParser {

    private RerankResponseParser() {
    }

    public static List<Double> parse(JsonNode body, int documentCount) {
        if (body == null) {
            throw new IllegalStateException("Empty re-ranker response");
        }
        JsonNode scores = body.get("scores");
        if (scores != null && scores.isArray()) {
            if (scores.size() != documentCount) {
                throw new IllegalStateException("Re-ranker returned " + scores.size() + " scores for " + documentCount + " documents");
            }
            List<Double> out = new ArrayList<>(documentCount);
            scores.forEach(s -> out.add(s.asDouble()));
            return out;
        }
        JsonNode results = body.isArray() ? body : body.get("results");
        if (results == null && body.has("data") && body.get("data").isArray()) {
            results = body.get("data"); // some gateways wrap Cohere-style results in "data"
        }
        if (results == null || !results.isArray()) {
            throw new IllegalStateException(
                    "Unrecognised re-ranker response: expected {\"scores\": [...]}, {\"results\": [{index, relevance_score}]} or [{index, score}]");
        }
        Double[] byIndex = new Double[documentCount];
        double lowest = Double.POSITIVE_INFINITY;
        for (JsonNode r : results) {
            JsonNode index = r.get("index");
            JsonNode score = r.has("relevance_score") ? r.get("relevance_score") : r.get("score");
            if (index == null || !index.canConvertToInt() || score == null || !score.isNumber()) {
                throw new IllegalStateException("Re-ranker result entries need an integer \"index\" and a numeric \"relevance_score\" or \"score\"");
            }
            int i = index.asInt();
            if (i < 0 || i >= documentCount) {
                throw new IllegalStateException("Re-ranker returned index " + i + " for " + documentCount + " documents");
            }
            byIndex[i] = score.asDouble();
            lowest = Math.min(lowest, score.asDouble());
        }
        double missing = Double.isInfinite(lowest) ? 0 : lowest - 1;
        return Arrays.stream(byIndex).map(d -> d == null ? missing : d).toList();
    }
}
