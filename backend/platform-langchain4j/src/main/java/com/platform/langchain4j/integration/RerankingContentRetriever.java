package com.platform.langchain4j.integration;

import com.platform.langchain4j.observability.OpenInferenceAttributes;
import com.platform.langchain4j.observability.OpenInferenceSpans;
import com.platform.langchain4j.observability.OpenInferenceTracing;
import com.platform.langchain4j.retrieval.RetrievalRelevance;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

/**
 * Per-knowledge-base re-ranking: retrieves {@code topK} candidates from the vector store, then runs
 * them through LangChain4j's {@link ReRankingContentAggregator} (the provider's {@code ScoringModel},
 * {@code maxResults = rerankTopN}, optional {@code minScore = rerankMinScore}). Done per retriever
 * rather than as the augmentor-level aggregator because each linked KB can have its own re-ranker /
 * settings (and none at all); the multi-KB {@code DefaultContentAggregator} fusion in
 * {@code RetrievalAugmentorFactoryImpl} still runs on top. If the re-ranker call itself fails at
 * runtime the turn degrades to plain vector order (truncated to {@code rerankTopN}) instead of
 * failing — same "a KB misconfiguration never breaks the turn" rule as embedding-model failures.
 */
public class RerankingContentRetriever implements ContentRetriever {

    private static final Logger log = LoggerFactory.getLogger(RerankingContentRetriever.class);

    private final ContentRetriever delegate;
    private final ReRankingContentAggregator aggregator;
    private final int rerankTopN;
    private final String displayName;

    public RerankingContentRetriever(ContentRetriever delegate, ReRankingContentAggregator aggregator, int rerankTopN, String displayName) {
        this.delegate = delegate;
        this.aggregator = aggregator;
        this.rerankTopN = rerankTopN;
        this.displayName = displayName;
    }

    @Override
    public List<Content> retrieve(Query query) {
        List<Content> candidates = delegate.retrieve(query);
        if (candidates.isEmpty()) {
            return candidates;
        }
        // OpenInference RERANKER span, nested under the current RETRIEVER span (TracingContentRetriever
        // makes it current for this synchronous call).
        OpenInferenceSpans spans = OpenInferenceTracing.spans();
        Span span = OpenInferenceTracing.tracer().spanBuilder("rerank " + displayName).startSpan();
        if (span.isRecording()) {
            spans.kind(span, OpenInferenceAttributes.KIND_RERANKER);
            span.setAttribute(OpenInferenceAttributes.RERANKER_MODEL_NAME, displayName);
            span.setAttribute(OpenInferenceAttributes.RERANKER_TOP_K, (long) rerankTopN);
            if (spans.captureContent()) {
                span.setAttribute(OpenInferenceAttributes.RERANKER_QUERY, query.text());
            }
            spans.documents(span, OpenInferenceAttributes.RERANKER_INPUT_DOCUMENTS, candidates);
        }
        try {
            List<Content> reranked = withRerankRelevance(aggregator.aggregate(Map.of(query, List.of(candidates))));
            spans.documents(span, OpenInferenceAttributes.RERANKER_OUTPUT_DOCUMENTS, reranked);
            span.setStatus(StatusCode.OK);
            return reranked;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            log.warn("Re-ranking failed for knowledge base '{}' — falling back to vector order: {}", displayName, e.toString());
            return candidates.stream().limit(rerankTopN).toList();
        } finally {
            span.end();
        }
    }

    /** Adds the normalised re-rank relevance ({@code RetrievalRelevance.rerank}) to each re-ranked chunk. */
    public static List<Content> withRerankRelevance(List<Content> reranked) {
        return reranked.stream().map(c -> {
            Object raw = c.metadata() == null ? null : c.metadata().get(ContentMetadata.RERANKED_SCORE);
            return raw instanceof Number n
                    ? RetrievalRelevance.withSegmentMetadata(c, Map.of(
                            RetrievalRelevance.RERANK_RELEVANCE,
                            RetrievalRelevance.rerank(n.doubleValue())))
                    : c;
        }).toList();
    }

    @Override
    public String toString() {
        return "RerankingContentRetriever{" + displayName + "}";
    }
}
