package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.infinispan.InfinispanEmbeddingStore;
import org.infinispan.client.hotrod.configuration.ConfigurationBuilder;
import org.springframework.stereotype.Component;

import java.util.Set;

/** Infinispan (Hot Rod): {@code host}, {@code port}, {@code username}; password = credential; cache = collection. */
@Component
public class InfinispanAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.INFINISPAN;
    }

    @Override
    public Set<Similarity> similarities() {
        return Set.of(Similarity.COSINE, Similarity.DOT_PRODUCT, Similarity.EUCLIDEAN);
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.identifier(name, 100, false);
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        ConfigurationBuilder config = new ConfigurationBuilder();
        config.addServer().host(Endpoints.require(spec.connection(), "host", "Host")).port(Endpoints.integer(spec.connection(), "port", 11222));
        config.connectionTimeout(8000).socketTimeout(30000).maxRetries(0);
        String user = Endpoints.str(spec.connection(), "username", null);
        if (user != null) {
            config.security().authentication().username(user).password(spec.credential() == null ? "" : spec.credential());
        }
        String similarity = switch (spec.similarity() == null ? Similarity.COSINE : spec.similarity()) {
            case COSINE -> "COSINE";
            case DOT_PRODUCT -> "INNER_PRODUCT";
            case EUCLIDEAN -> "L2";
        };
        return InfinispanEmbeddingStore.builder()
                .infinispanConfigBuilder(config)
                .cacheName(collection)
                .dimension(dimension)
                .similarity(similarity)
                .packageName("platform_" + collection)
                .fileName("platform_" + collection + ".proto")
                .createCache(create)
                .registerSchema(create)
                .build();
    }
}
