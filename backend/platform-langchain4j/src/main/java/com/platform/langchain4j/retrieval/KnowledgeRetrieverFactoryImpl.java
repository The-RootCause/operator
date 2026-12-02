package com.platform.langchain4j.retrieval;

import com.platform.domain.KnowledgeBase;
import com.platform.domain.integration.RetrievalSettings;
import com.platform.langchain4j.integration.RerankingContentRetriever;
import com.platform.langchain4j.observability.TracingEmbeddingModel;
import com.platform.langchain4j.util.JsonNodes;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

/**
 * Per-KB retrieval pipeline (docs/retrieval.md):
 * <pre>
 * vector search ─ normalise + minRelevance ─┐
 *                                            ├─ RRF (hybrid only) ─ re-rank (optional) ─ stats/weak_hit
 * keyword search ─ normalise + minRelevance ─┘
 * </pre>
 * With no new settings ({@code mode: vector}, no {@code minRelevance}, no LLM re-ranker) the chunks
 * returned are exactly the pre-hybrid ones: normalisation only annotates metadata.
 */
@Component
public class KnowledgeRetrieverFactoryImpl implements KnowledgeRetrieverFactory {

    private static final int DEFAULT_MAX_RESULTS = 5;
    private static final double DEFAULT_MIN_SCORE = 0.6;

    @Override
    public ContentRetriever retrieverFor(KnowledgeBase knowledgeBase, DataSource dataSource, EmbeddingModel embeddingModel) {
        PgVectorEmbeddingStore embeddingStore = PgVectorEmbeddingStore.datasourceBuilder()
                .datasource(dataSource)
                .table(knowledgeBase.vectorStoreRef())
                .dimension(embeddingModel.dimension())
                // Table lifecycle (create/drop) is owned by the KB ingestion pipeline, not
                // per-turn assembly — never create or drop it here.
                .createTable(false)
                .dropTableFirst(false)
                .build();

        int maxResults = JsonNodes.asInt(knowledgeBase.chunkingConfig(), "maxResults", DEFAULT_MAX_RESULTS);
        double minScore = JsonNodes.asDouble(knowledgeBase.chunkingConfig(), "minScore", DEFAULT_MIN_SCORE);

        return EmbeddingStoreContentRetriever.builder()
                .embeddingStore(embeddingStore)
                .embeddingModel(TracingEmbeddingModel.wrap(embeddingModel))
                .maxResults(maxResults)
                .minScore(minScore)
                .displayName(knowledgeBase.slug())
                .build();
    }

    @Override
    public ContentRetriever retrieverFor(String displayName, EmbeddingStore<TextSegment> embeddingStore,
                                         EmbeddingModel embeddingModel, RetrievalSettings settings, ScoringModel scoringModel,
                                         Filter filter) {
        return retrieverFor(displayName, embeddingStore, embeddingModel, settings, scoringModel, filter, null);
    }

    @Override
    public ContentRetriever retrieverFor(String displayName, EmbeddingStore<TextSegment> embeddingStore,
                                         EmbeddingModel embeddingModel, RetrievalSettings settings, ScoringModel scoringModel,
                                         Filter filter, KeywordSearch keywordSearch) {
        int fetch = scoringModel == null ? Math.max(1, settings.topK()) : settings.fetchCount();
        var builder = EmbeddingStoreContentRetriever.builder()
                .embeddingStore(embeddingStore)
                .embeddingModel(TracingEmbeddingModel.wrap(embeddingModel))
                .maxResults(fetch)
                // When reranking, the reranker's own cut-off (rerankMinScore) decides — vector candidates
                // aren't pre-filtered by the similarity minScore, which would starve the reranker.
                .minScore(scoringModel == null ? settings.minScore() : 0.0)
                .displayName(displayName);
        if (filter != null) {
            builder.filter(filter);
        }
        ContentRetriever candidates = new RelevanceScoringRetriever(builder.build(), RetrievalRelevance.SOURCE_VECTOR, settings.minRelevance());
        boolean hybrid = settings.hybrid() && keywordSearch != null;
        if (hybrid) {
            ContentRetriever keyword = new RelevanceScoringRetriever(
                    query -> keywordSearch.search(query.text(), fetch), RetrievalRelevance.SOURCE_KEYWORD, settings.minRelevance());
            candidates = new HybridContentRetriever(candidates, keyword, ReciprocalRankFusion.DEFAULT_K, fetch);
        }
        ContentRetriever pipeline = scoringModel == null ? candidates : reranking(candidates, scoringModel, settings, displayName);
        return new RetrievalStatsRetriever(pipeline, settings.mode(),
                hybrid ? RetrievalSettings.MODE_HYBRID : RetrievalSettings.MODE_VECTOR, settings.minRelevance(),
                settings.weakHitThreshold());
    }

    /** Wraps any candidate retriever with re-ranking; public-static so the test-query "compare" path reuses the exact runtime wiring. */
    public static ContentRetriever reranking(ContentRetriever candidates, ScoringModel scoringModel, RetrievalSettings settings, String displayName) {
        int topN = Math.max(1, settings.rerankKeepTop());
        ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(settings.rerankMinScore())
                .maxResults(topN)
                .build();
        return new RerankingContentRetriever(candidates, aggregator, topN, displayName);
    }
}
