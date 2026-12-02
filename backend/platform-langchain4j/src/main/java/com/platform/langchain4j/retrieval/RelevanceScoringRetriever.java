package com.platform.langchain4j.retrieval;

import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import io.opentelemetry.api.trace.Span;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-retriever normalisation (before any fusion or re-ranking): stamps each hit with its
 * normalised {@link RetrievalRelevance#RELEVANCE} and {@link RetrievalRelevance#SOURCE}, then drops
 * hits below {@code minRelevance} (when set). Records {@code retrieval.<source>.candidates} and
 * {@code retrieval.<source>.dropped_below_min_relevance} on the current (RETRIEVER) span.
 *
 * <p>Vector hits are normalised from {@link ContentMetadata#SCORE}; keyword hits arrive already
 * normalised in {@link RetrievalRelevance#KEYWORD_SCORE}.
 */
public final class RelevanceScoringRetriever implements ContentRetriever {

    private final ContentRetriever delegate;
    private final String source;
    private final Double minRelevance;

    public RelevanceScoringRetriever(ContentRetriever delegate, String source, Double minRelevance) {
        this.delegate = delegate;
        this.source = source;
        this.minRelevance = minRelevance;
    }

    @Override
    public List<Content> retrieve(Query query) {
        List<Content> raw = delegate.retrieve(query);
        List<Content> scored = score(raw, source, minRelevance);
        Span span = Span.current();
        if (span.isRecording()) {
            span.setAttribute("retrieval." + source + ".candidates", (long) (raw == null ? 0 : raw.size()));
            span.setAttribute("retrieval." + source + ".dropped_below_min_relevance",
                    (long) ((raw == null ? 0 : raw.size()) - scored.size()));
        }
        return scored;
    }

    /** Pure core of {@link #retrieve}: annotate + filter. */
    public static List<Content> score(List<Content> raw, String source, Double minRelevance) {
        List<Content> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (Content c : raw) {
            Double relevance = relevanceOf(c, source);
            if (minRelevance != null && (relevance == null || relevance < minRelevance)) {
                continue;
            }
            Map<String, Object> values = new LinkedHashMap<>();
            values.put(RetrievalRelevance.SOURCE, source);
            if (relevance != null) {
                values.put(RetrievalRelevance.RELEVANCE, relevance);
            }
            out.add(RetrievalRelevance.withSegmentMetadata(c, values));
        }
        return out;
    }

    private static Double relevanceOf(Content c, String source) {
        if (RetrievalRelevance.SOURCE_KEYWORD.equals(source)) {
            Double k = RetrievalRelevance.segmentDouble(c, RetrievalRelevance.KEYWORD_SCORE);
            return k == null ? null : RetrievalRelevance.keyword(k);
        }
        Object score = c.metadata() == null ? null : c.metadata().get(ContentMetadata.SCORE);
        return score instanceof Number n ? RetrievalRelevance.vector(n.doubleValue()) : null;
    }
}
