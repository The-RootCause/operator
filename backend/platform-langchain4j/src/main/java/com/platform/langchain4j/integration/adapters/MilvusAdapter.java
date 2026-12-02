package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.milvus.MilvusEmbeddingStore;
import io.milvus.param.MetricType;
import org.springframework.stereotype.Component;

import java.util.Set;

/** Milvus / Zilliz Cloud: {@code uri}, token = credential, {@code databaseName}. Creates the collection on build. */
@Component
public class MilvusAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.MILVUS;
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
        MetricType metric = switch (spec.similarity() == null ? Similarity.COSINE : spec.similarity()) {
            case COSINE -> MetricType.COSINE;
            case DOT_PRODUCT -> MetricType.IP;
            case EUCLIDEAN -> MetricType.L2;
        };
        var builder = MilvusEmbeddingStore.builder()
                .uri(Endpoints.require(spec.connection(), "uri", "URI"))
                .databaseName(Endpoints.str(spec.connection(), "databaseName", "default"))
                .collectionName(collection)
                .dimension(dimension)
                .metricType(metric)
                .autoFlushOnInsert(true);
        if (spec.credential() != null && !spec.credential().isBlank()) {
            builder.token(spec.credential());
        }
        return builder.build();
    }
}
