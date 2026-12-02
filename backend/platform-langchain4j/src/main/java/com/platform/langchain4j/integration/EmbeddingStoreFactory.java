package com.platform.langchain4j.integration;

import com.platform.domain.integration.MetadataField;
import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.retrieval.KeywordSearch;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;

import java.util.Optional;
import java.util.Set;

/**
 * Builds the LangChain4j {@link EmbeddingStore} for one environment's collection of a vector
 * database connection ({@link VectorDatabaseSpec}, credential already resolved for that
 * environment). The built-in store is PgVectorEmbeddingStore on the platform DataSource; every other
 * provider goes through its {@code integration.adapters.VectorStoreAdapter}.
 */
public interface EmbeddingStoreFactory {

    /**
     * @param collection the environment's collection name, already passed through {@link #normalizeCollection}
     * @param mode       READ never creates; WRITE creates when missing; REBUILD drops + recreates (built-in only)
     */
    EmbeddingStore<TextSegment> create(VectorDatabaseSpec spec, String collection, int dimension, StoreMode mode);

    /**
     * Contract v2 §3 round trip in one environment: REACH, CREATE_COLLECTION (or CHECK_COLLECTION),
     * WRITE_SAMPLES (3 fixed passages embedded with {@link ProbeEmbeddingModel}), SEARCH (right passage
     * first), FILTER (by {@code filterField}, or the built-in sample tag), DELETE_SAMPLES. 10s per step;
     * a failure skips the rest. Never throws.
     */
    RoundTripResult roundTrip(VectorDatabaseSpec spec, String collection, int dimension, boolean createCollection,
                              MetadataField filterField);

    /** True when an adapter exists (GA). */
    boolean supports(VectorDatabaseProvider provider);

    /** Provider naming rules applied to a wizard collection name. */
    String normalizeCollection(VectorDatabaseProvider provider, String name);

    Set<Similarity> similarities(VectorDatabaseProvider provider);

    boolean supportsMetadataFilter(VectorDatabaseProvider provider);

    /** True when the store can run full-text keyword search (hybrid retrieval): Postgres stores only. */
    default boolean supportsKeywordSearch(VectorDatabaseProvider provider) {
        return provider == VectorDatabaseProvider.PGVECTOR_BUILTIN || provider == VectorDatabaseProvider.PGVECTOR;
    }

    /**
     * Keyword search over {@code collection}, or empty when the store can't do it (every store but
     * Postgres keeps vector-only retrieval). {@code metadataKey}/{@code metadataValue} (nullable)
     * scope it inside a shared collection, like the vector search's filter.
     */
    default Optional<KeywordSearch> keywordSearch(
            VectorDatabaseSpec spec, String collection, String language, String metadataKey, String metadataValue) {
        return Optional.empty();
    }
}
