package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.mariadb.MariaDBDistanceType;
import dev.langchain4j.store.embedding.mariadb.MariaDbEmbeddingStore;
import org.springframework.stereotype.Component;

import java.util.Set;

/** MariaDB 11.7+ vector: {@code jdbcUrl} (jdbc:mariadb://…), {@code user}; password = credential; table = collection. */
@Component
public class MariaDbAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.MARIADB;
    }

    @Override
    public Set<Similarity> similarities() {
        return Set.of(Similarity.COSINE, Similarity.EUCLIDEAN);
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.identifier(name, 64, true);
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        String url = Endpoints.require(spec.connection(), "jdbcUrl", "JDBC URL");
        if (!url.startsWith("jdbc:mariadb://")) {
            throw new IllegalArgumentException("JDBC URL must start with jdbc:mariadb://");
        }
        return MariaDbEmbeddingStore.builder()
                .url(url + (url.contains("?") ? "&" : "?") + "connectTimeout=8000")
                .user(Endpoints.require(spec.connection(), "user", "User"))
                .password(spec.credential() == null ? "" : spec.credential())
                .table(collection)
                .dimension(dimension)
                .distanceType(spec.similarity() == Similarity.EUCLIDEAN ? MariaDBDistanceType.EUCLIDEAN : MariaDBDistanceType.COSINE)
                .createTable(create)
                .build();
    }
}
