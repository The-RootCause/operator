package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;

import java.util.Optional;
import java.util.Set;

/**
 * One small adapter per vector database provider: maps the provider's catalog fields
 * ({@code spec.connection()}, keys = platform-application's {@code VectorDatabaseFields}) and the
 * environment's credential onto that provider's LangChain4j {@link EmbeddingStore} builder. Everything
 * else — CRUD, the round-trip test, ingestion, retrieval, reranking — is generic code over the
 * {@code EmbeddingStore} interface. Provider quirks stay inside the adapter.
 */
public interface VectorStoreAdapter {

    VectorDatabaseProvider provider();

    /**
     * @param collection already normalized via {@link #normalizeCollection}
     * @param create     create the collection/index/table when missing (the wizard's CREATE mode and
     *                   ingestion); false for retrieval and the EXISTING mode
     */
    EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) throws Exception;

    /** Cheap reachability/auth check. Default: TCP connect to the endpoint found in the connection fields. */
    default void reach(VectorDatabaseSpec spec) throws Exception {
        Endpoints.tcpProbe(spec.connection());
    }

    /** Empty when the provider has no cheap existence check (the CHECK step then just opens the store). */
    default Optional<Boolean> collectionExists(VectorDatabaseSpec spec, String collection) throws Exception {
        return Optional.empty();
    }

    /** Similarities this provider's LangChain4j store can be created with. */
    default Set<Similarity> similarities() {
        return Set.of(Similarity.COSINE);
    }

    /** Provider naming rules (case, allowed characters, length) applied to the wizard's collection name. */
    default String normalizeCollection(String name) {
        return name;
    }

    /** Whether metadata filters work (KB scoping in shared collections, the FILTER test step). */
    default boolean supportsMetadataFilter() {
        return true;
    }
}
