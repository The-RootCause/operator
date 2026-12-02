package com.platform.langchain4j.integration.adapters;

import com.alicloud.openservices.tablestore.SyncClient;
import com.alicloud.openservices.tablestore.model.search.vector.VectorMetricType;
import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.tablestore.TablestoreEmbeddingStore;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** Alibaba Cloud Tablestore: {@code endpoint}, {@code instanceName}, {@code accessKeyId}; access key secret = credential. */
@Component
public class TablestoreAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.TABLESTORE;
    }

    @Override
    public Set<Similarity> similarities() {
        return Set.of(Similarity.COSINE, Similarity.DOT_PRODUCT, Similarity.EUCLIDEAN);
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.identifier(name, 255, false);
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        if (spec.credential() == null || spec.credential().isBlank()) {
            throw new IllegalArgumentException("Tablestore needs the access key secret");
        }
        SyncClient client = new SyncClient(Endpoints.require(spec.connection(), "endpoint", "Endpoint"),
                Endpoints.require(spec.connection(), "accessKeyId", "Access key id"), spec.credential(),
                Endpoints.require(spec.connection(), "instanceName", "Instance"));
        VectorMetricType metric = switch (spec.similarity() == null ? Similarity.COSINE : spec.similarity()) {
            case COSINE -> VectorMetricType.COSINE;
            case DOT_PRODUCT -> VectorMetricType.DOT_PRODUCT;
            case EUCLIDEAN -> VectorMetricType.EUCLIDEAN;
        };
        TablestoreEmbeddingStore store = new TablestoreEmbeddingStore(client, collection, collection + "_index",
                "id", "text", "embedding", dimension, metric, List.of());
        if (create) {
            store.init();
        }
        return store;
    }
}
