package com.platform.langchain4j.retrieval;

import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import io.opentelemetry.api.trace.Span;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Hybrid retrieval: runs the (already normalised) vector and keyword retrievers and fuses them with
 * {@link ReciprocalRankFusion}, keeping {@code limit} chunks. The keyword side fails open: if the
 * full-text query throws, the vector list alone is returned (span attribute
 * {@code retrieval.keyword.error}), so hybrid never makes a turn worse than vector-only.
 */
public final class HybridContentRetriever implements ContentRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridContentRetriever.class);

    private final ContentRetriever vector;
    private final ContentRetriever keyword;
    private final int k;
    private final int limit;

    public HybridContentRetriever(ContentRetriever vector, ContentRetriever keyword, int k, int limit) {
        this.vector = vector;
        this.keyword = keyword;
        this.k = k;
        this.limit = limit;
    }

    @Override
    public List<Content> retrieve(Query query) {
        List<Content> vectorHits = vector.retrieve(query);
        List<Content> keywordHits;
        try {
            keywordHits = keyword.retrieve(query);
        } catch (RuntimeException e) {
            log.warn("Keyword search failed — using vector results only: {}", e.toString());
            Span span = Span.current();
            if (span.isRecording()) {
                span.setAttribute("retrieval.keyword.error", e.getClass().getSimpleName());
            }
            return vectorHits.size() > limit ? vectorHits.subList(0, limit) : vectorHits;
        }
        return ReciprocalRankFusion.fuse(List.of(vectorHits, keywordHits), k, limit);
    }
}
