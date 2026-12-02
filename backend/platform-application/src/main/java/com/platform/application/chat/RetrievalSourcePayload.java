package com.platform.application.chat;

import com.platform.langchain4j.retrieval.RetrievalRelevance;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shape of one {@code sources[*]} entry of a {@code RETRIEVAL} trace span — what the conversation
 * timeline's {@code kb_retrieval} event returns verbatim. Besides the segment {@code text} and its
 * {@code metadata} (knowledgeBaseId, sourceId, sourceUri, …) it carries the two scores LangChain4j
 * already attaches to each retrieved {@link Content}: {@code score} (vector similarity,
 * {@link ContentMetadata#SCORE}, set by {@code EmbeddingStoreContentRetriever}) and
 * {@code rerankScore} ({@link ContentMetadata#RERANKED_SCORE}, set by {@code ReRankingContentAggregator}
 * — which copies the original metadata, so a re-ranked source carries both). Either is {@code null}
 * when absent (no reranker attached, a reranker failure that fell back to vector order, or a
 * retriever that doesn't score). Same extraction as {@code KnowledgeBaseTestQueryService.toMatch},
 * so the debug timeline and the KB test-query panel agree.
 *
 * <p>Plus the normalised relevance work (docs/retrieval.md): {@code relevance} (re-rank relevance
 * when re-ranked, else the pre-fusion relevance, 0..1), {@code retrievalSource} ({@code vector},
 * {@code keyword}, {@code vector+keyword}) and {@code rrfScore} (hybrid); the internal
 * {@code retrieval_*} metadata keys are lifted out of {@code metadata}.
 */
final class RetrievalSourcePayload {

    private RetrievalSourcePayload() {
    }

    static Map<String, Object> of(Content content) {
        Map<String, Object> source = new HashMap<>();
        source.put("text", content.textSegment() != null ? content.textSegment().text() : null);
        Map<String, Object> metadata = content.textSegment() != null && content.textSegment().metadata() != null
                ? new LinkedHashMap<>(content.textSegment().metadata().toMap())
                : new LinkedHashMap<>();
        RetrievalRelevance.KEYS.forEach(metadata::remove);
        source.put("metadata", metadata);
        source.put("score", numberOrNull(content, ContentMetadata.SCORE));
        source.put("rerankScore", numberOrNull(content, ContentMetadata.RERANKED_SCORE));
        source.put("relevance", RetrievalRelevance.finalRelevance(content));
        source.put("rrfScore", RetrievalRelevance.segmentDouble(content, RetrievalRelevance.RRF_SCORE));
        source.put("retrievalSource", content.textSegment() == null || content.textSegment().metadata() == null ? null
                : content.textSegment().metadata().getString(RetrievalRelevance.SOURCE));
        return source;
    }

    /**
     * True when the retrieval was weak: no source reaches its KB's weak-hit threshold
     * ({@code retrieval.weakHitThreshold}, default 0.5). Null when no source carries a relevance.
     */
    static Boolean weakHit(List<Content> contents) {
        return RetrievalRelevance.weakHit(contents);
    }

    private static Double numberOrNull(Content content, ContentMetadata key) {
        Map<ContentMetadata, Object> metadata = content.metadata();
        Object raw = metadata == null ? null : metadata.get(key);
        return raw instanceof Number number ? number.doubleValue() : null;
    }
}
