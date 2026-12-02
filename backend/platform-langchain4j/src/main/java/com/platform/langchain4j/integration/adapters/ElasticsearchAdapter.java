package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.elasticsearch.ElasticsearchEmbeddingStore;
import org.springframework.stereotype.Component;

/**
 * Elasticsearch (kNN dense vectors): {@code serverUrl}; with {@code userName} the credential is the
 * password, without it the credential is an API key. Index = collection (lower-case); created on first write.
 */
@Component
public class ElasticsearchAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.ELASTICSEARCH;
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.lowerDash(name, 200).replace("__", "--");
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        var builder = ElasticsearchEmbeddingStore.builder()
                .serverUrl(Endpoints.require(spec.connection(), "serverUrl", "Server URL"))
                .indexName(collection);
        String user = Endpoints.str(spec.connection(), "userName", null);
        if (user != null) {
            builder.userName(user).password(spec.credential());
        } else if (spec.credential() != null && !spec.credential().isBlank()) {
            builder.apiKey(spec.credential());
        }
        return builder.build();
    }
}
