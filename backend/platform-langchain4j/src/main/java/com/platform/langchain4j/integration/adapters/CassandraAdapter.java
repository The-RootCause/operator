package com.platform.langchain4j.integration.adapters;

import com.dtsx.astra.sdk.cassio.CassandraSimilarityMetric;
import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.cassandra.CassandraEmbeddingStore;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;

/** Apache Cassandra 5 (vector search): {@code contactPoints}, {@code port}, {@code localDataCenter}, {@code keyspace}, {@code userName}; password = credential. */
@Component
public class CassandraAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.CASSANDRA;
    }

    @Override
    public Set<Similarity> similarities() {
        return Set.of(Similarity.COSINE, Similarity.DOT_PRODUCT, Similarity.EUCLIDEAN);
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.identifier(name, 48, true);
    }

    static CassandraSimilarityMetric metric(Similarity similarity) {
        return switch (similarity == null ? Similarity.COSINE : similarity) {
            case COSINE -> CassandraSimilarityMetric.COSINE;
            case DOT_PRODUCT -> CassandraSimilarityMetric.DOT_PRODUCT;
            case EUCLIDEAN -> CassandraSimilarityMetric.EUCLIDEAN;
        };
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        var builder = CassandraEmbeddingStore.builder()
                .contactPoints(Arrays.stream(Endpoints.require(spec.connection(), "contactPoints", "Contact points").split(","))
                        .map(String::trim).filter(s -> !s.isEmpty()).toList())
                .port(Endpoints.integer(spec.connection(), "port", 9042))
                .localDataCenter(Endpoints.str(spec.connection(), "localDataCenter", "datacenter1"))
                .keyspace(Endpoints.require(spec.connection(), "keyspace", "Keyspace"))
                .table(collection)
                .dimension(dimension)
                .metric(metric(spec.similarity()));
        String user = Endpoints.str(spec.connection(), "userName", null);
        if (user != null) {
            builder.userName(user).password(spec.credential());
        }
        return builder.build();
    }
}
