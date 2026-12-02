package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.opensearch.OpenSearchEmbeddingStore;
import org.springframework.stereotype.Component;

/** OpenSearch k-NN: {@code serverUrl}; with {@code userName} the credential is the password, else an API key. Index = collection. */
@Component
public class OpenSearchAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.OPENSEARCH;
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.lowerDash(name, 200).replace("__", "--");
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        var builder = OpenSearchEmbeddingStore.builder()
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
