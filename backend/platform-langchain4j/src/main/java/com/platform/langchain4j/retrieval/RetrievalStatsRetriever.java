package com.platform.langchain4j.retrieval;

import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import io.opentelemetry.api.trace.Span;

import java.util.List;
import java.util.Map;

/**
 * Outermost stage of a KB retriever: records the result's score distribution on the current
 * RETRIEVER span — {@code retrieval.mode} (requested), {@code retrieval.mode_effective} (what ran:
 * {@code vector} when hybrid isn't supported by the store), {@code retrieval.min_relevance},
 * {@code retrieval.results}, {@code retrieval.relevance.max|min|mean|median} and
 * {@code retrieval.weak_hit_threshold} and {@code retrieval.weak_hit} (see {@link RetrievalRelevance.Stats}).
 * Each returned chunk is stamped with this KB's threshold so the turn-level {@code weakHit}
 * ({@link RetrievalRelevance#weakHit}) judges fused multi-KB results per KB.
 */
public final class RetrievalStatsRetriever implements ContentRetriever {

    private final ContentRetriever delegate;
    private final String mode;
    private final String effectiveMode;
    private final Double minRelevance;
    private final double weakHitThreshold;

    public RetrievalStatsRetriever(ContentRetriever delegate, String mode, String effectiveMode, Double minRelevance,
                                   double weakHitThreshold) {
        this.delegate = delegate;
        this.mode = mode;
        this.effectiveMode = effectiveMode;
        this.minRelevance = minRelevance;
        this.weakHitThreshold = weakHitThreshold;
    }

    @Override
    public List<Content> retrieve(Query query) {
        List<Content> contents = stamp(delegate.retrieve(query), weakHitThreshold);
        Span span = Span.current();
        if (span.isRecording()) {
            RetrievalRelevance.Stats stats = RetrievalRelevance.Stats.of(contents, weakHitThreshold);
            span.setAttribute("retrieval.weak_hit_threshold", weakHitThreshold);
            span.setAttribute("retrieval.mode", mode);
            span.setAttribute("retrieval.mode_effective", effectiveMode);
            if (minRelevance != null) {
                span.setAttribute("retrieval.min_relevance", minRelevance);
            }
            span.setAttribute("retrieval.results", (long) stats.count());
            if (stats.max() != null) {
                span.setAttribute("retrieval.relevance.max", stats.max());
                span.setAttribute("retrieval.relevance.min", stats.min());
                span.setAttribute("retrieval.relevance.mean", stats.mean());
                span.setAttribute("retrieval.relevance.median", stats.median());
            }
            span.setAttribute("retrieval.weak_hit", stats.weakHit());
        }
        return contents;
    }

    /** Stamps the KB's weak-hit threshold on each chunk (only when it isn't the default, to keep chunks untouched otherwise). */
    static List<Content> stamp(List<Content> contents, double threshold) {
        if (contents == null || threshold == RetrievalRelevance.WEAK_HIT_THRESHOLD) {
            return contents;
        }
        return contents.stream()
                .map(c -> RetrievalRelevance.withSegmentMetadata(c, Map.of(RetrievalRelevance.WEAK_HIT_THRESHOLD_KEY, threshold)))
                .toList();
    }
}
