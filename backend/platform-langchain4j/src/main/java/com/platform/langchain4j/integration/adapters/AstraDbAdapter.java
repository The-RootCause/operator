package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.cassandra.CassandraEmbeddingStore;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;

/** DataStax Astra DB (serverless Cassandra): token = credential, {@code databaseId}, {@code databaseRegion}, {@code keyspace}. */
@Component
public class AstraDbAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.ASTRA_DB;
    }

    @Override
    public Set<Similarity> similarities() {
        return Set.of(Similarity.COSINE, Similarity.DOT_PRODUCT, Similarity.EUCLIDEAN);
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.identifier(name, 48, true);
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        if (spec.credential() == null || spec.credential().isBlank()) {
            throw new IllegalArgumentException("Astra DB needs an application token");
        }
        UUID databaseId;
        try {
            databaseId = UUID.fromString(Endpoints.require(spec.connection(), "databaseId", "Database id"));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Database id must be the Astra database UUID");
        }
        try {
            return buildAstra(spec, collection, dimension, databaseId);
        } catch (RuntimeException e) {
            // The Astra SDK surfaces auth/unknown-database errors as bare RuntimeExceptions.
            throw new IllegalStateException("Astra DB couldn't open the database — check the token, database id and region", e);
        }
    }

    private static EmbeddingStore<TextSegment> buildAstra(VectorDatabaseSpec spec, String collection, int dimension, UUID databaseId) {
        return CassandraEmbeddingStore.builderAstra()
                .token(spec.credential())
                .databaseId(databaseId)
                .databaseRegion(Endpoints.require(spec.connection(), "databaseRegion", "Region"))
                .keyspace(Endpoints.str(spec.connection(), "keyspace", "default_keyspace"))
                .table(collection)
                .dimension(dimension)
                .metric(CassandraAdapter.metric(spec.similarity()))
                .build();
    }
}
