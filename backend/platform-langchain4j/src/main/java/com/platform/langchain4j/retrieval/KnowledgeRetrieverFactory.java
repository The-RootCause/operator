package com.platform.langchain4j.retrieval;

import com.platform.domain.KnowledgeBase;
import com.platform.domain.integration.RetrievalSettings;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;

import javax.sql.DataSource;

/**
 * Builds a {@link ContentRetriever} over a single {@link KnowledgeBase}'s pgvector-backed table.
 * Composing multiple KBs' retrievers into one is the caller's job ({@code AgentAssembler}) — this
 * factory only builds one at a time.
 *
 * <p>Deviation from the original spec: an {@link EmbeddingModel} parameter was added. Embedding the
 * query text at retrieval time requires a live embedding model (provider + API key), the same way
 * {@code ChatModelFactory} needs a decrypted API key — this module never fetches/decrypts
 * credentials itself, so the already-built model must be handed in by the caller (mirrors how
 * {@code AssemblyRequest.decryptedApiKey} is already-resolved rather than looked up here).
 */
public interface KnowledgeRetrieverFactory {

    ContentRetriever retrieverFor(KnowledgeBase knowledgeBase, DataSource dataSource, EmbeddingModel embeddingModel);

    /**
     * Store-agnostic variant used by every caller since pluggable vector stores: the store is
     * already built (platform-application resolves the KB's connection via
     * {@code EmbeddingStoreFactory}), {@code settings} are the already-resolved effective settings
     * (agent override → KB → defaults) and {@code scoringModel} is non-null only when re-ranking
     * applies — in which case {@code rerankCandidates} candidates are fetched and re-ranked down to
     * {@code rerankKeepTop} via {@code ReRankingContentAggregator}. {@code filter} (nullable) scopes
     * the search, e.g. to one KB's vectors in a collection shared by several KBs.
     */
    ContentRetriever retrieverFor(String displayName, EmbeddingStore<TextSegment> embeddingStore,
                                  EmbeddingModel embeddingModel, RetrievalSettings settings,
                                  ScoringModel scoringModel,
                                  Filter filter);

    /**
     * Same, plus hybrid retrieval: when {@code settings.hybrid()} and {@code keywordSearch} is non-null
     * (the store is Postgres), vector and keyword hits are normalised, floored by
     * {@code settings.minRelevance()} and fused with Reciprocal Rank Fusion before re-ranking. A null
     * {@code keywordSearch} keeps vector-only retrieval (and the span says {@code mode_effective=vector}).
     */
    ContentRetriever retrieverFor(String displayName, EmbeddingStore<TextSegment> embeddingStore,
                                  EmbeddingModel embeddingModel, RetrievalSettings settings,
                                  ScoringModel scoringModel,
                                  Filter filter, KeywordSearch keywordSearch);
}
