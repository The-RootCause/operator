package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.integration.EmbeddingStoreFactoryImpl;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.chroma.ChromaApiVersion;
import dev.langchain4j.store.embedding.chroma.ChromaEmbeddingStore;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;

/** Chroma (v2 API): {@code url}, {@code tenant}, {@code database}; optional token = credential (Bearer). Cosine; collection created on build. */
@Component
public class ChromaAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.CHROMA;
    }

    @Override
    public String normalizeCollection(String name) {
        return name.replaceAll("[^A-Za-z0-9_.-]+", "-");
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        var builder = ChromaEmbeddingStore.builder()
                .baseUrl(EmbeddingStoreFactoryImpl.parseUrl(Endpoints.require(spec.connection(), "url", "URL"), 8000).toString())
                .apiVersion(ChromaApiVersion.V2)
                .tenantName(Endpoints.str(spec.connection(), "tenant", "default_tenant"))
                .databaseName(Endpoints.str(spec.connection(), "database", "default_database"))
                .collectionName(collection)
                .timeout(Duration.ofSeconds(8));
        if (spec.credential() != null && !spec.credential().isBlank()) {
            builder.customHeaders(Map.of("Authorization", "Bearer " + spec.credential()));
        }
        return builder.build();
    }
}
