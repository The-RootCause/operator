package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.couchbase.CouchbaseEmbeddingStore;
import org.springframework.stereotype.Component;

/** Couchbase (vector search index): {@code clusterUrl}, {@code username}, {@code bucketName}, {@code scopeName}; password = credential. */
@Component
public class CouchbaseAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.COUCHBASE;
    }

    @Override
    public String normalizeCollection(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]+", "_");
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        return CouchbaseEmbeddingStore.builder()
                .clusterUrl(Endpoints.require(spec.connection(), "clusterUrl", "Cluster URL"))
                .username(Endpoints.require(spec.connection(), "username", "Username"))
                .password(spec.credential() == null ? "" : spec.credential())
                .bucketName(Endpoints.require(spec.connection(), "bucketName", "Bucket"))
                .scopeName(Endpoints.str(spec.connection(), "scopeName", "_default"))
                .collectionName(collection)
                .searchIndexName(collection + "_vector")
                .dimensions(dimension)
                .bucketTimeout(8)
                .build();
    }
}
