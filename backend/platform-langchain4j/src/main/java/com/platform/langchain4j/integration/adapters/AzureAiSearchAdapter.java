package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.azure.search.AzureAiSearchEmbeddingStore;
import org.springframework.stereotype.Component;

/** Azure AI Search: {@code endpoint}, admin API key = credential; index = collection (created/updated in CREATE mode). */
@Component
public class AzureAiSearchAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.AZURE_AI_SEARCH;
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.lowerDash(name, 128).replace("--", "-");
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        if (spec.credential() == null || spec.credential().isBlank()) {
            throw new IllegalArgumentException("Azure AI Search needs an admin API key");
        }
        return AzureAiSearchEmbeddingStore.builder()
                .endpoint(Endpoints.require(spec.connection(), "endpoint", "Endpoint"))
                .apiKey(spec.credential())
                .indexName(collection)
                .dimensions(dimension)
                .createOrUpdateIndex(create)
                .build();
    }
}
