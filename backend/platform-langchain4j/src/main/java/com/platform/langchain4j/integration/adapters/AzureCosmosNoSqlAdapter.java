package com.platform.langchain4j.integration.adapters;

import com.azure.cosmos.models.CosmosVectorDataType;
import com.azure.cosmos.models.CosmosVectorDistanceFunction;
import com.azure.cosmos.models.CosmosVectorEmbedding;
import com.azure.cosmos.models.CosmosVectorEmbeddingPolicy;
import com.azure.cosmos.models.ExcludedPath;
import com.azure.cosmos.models.IncludedPath;
import com.azure.cosmos.models.IndexingMode;
import com.azure.cosmos.models.IndexingPolicy;
import com.azure.cosmos.models.CosmosVectorIndexSpec;
import com.azure.cosmos.models.CosmosVectorIndexType;
import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.azure.cosmos.nosql.AzureCosmosDbNoSqlEmbeddingStore;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** Azure Cosmos DB for NoSQL (vector search): {@code endpoint}, key = credential, {@code databaseName}; container = collection. */
@Component
public class AzureCosmosNoSqlAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.AZURE_COSMOS_NOSQL;
    }

    @Override
    public Set<Similarity> similarities() {
        return Set.of(Similarity.COSINE, Similarity.DOT_PRODUCT, Similarity.EUCLIDEAN);
    }

    @Override
    public String normalizeCollection(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]+", "-");
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        if (spec.credential() == null || spec.credential().isBlank()) {
            throw new IllegalArgumentException("Cosmos DB needs an account key");
        }
        CosmosVectorEmbedding embedding = new CosmosVectorEmbedding()
                .setPath("/embedding")
                .setDataType(CosmosVectorDataType.FLOAT32)
                .setEmbeddingDimensions(dimension)
                .setDistanceFunction(switch (spec.similarity() == null ? Similarity.COSINE : spec.similarity()) {
                    case COSINE -> CosmosVectorDistanceFunction.COSINE;
                    case DOT_PRODUCT -> CosmosVectorDistanceFunction.DOT_PRODUCT;
                    case EUCLIDEAN -> CosmosVectorDistanceFunction.EUCLIDEAN;
                });
        CosmosVectorEmbeddingPolicy policy = new CosmosVectorEmbeddingPolicy();
        policy.setCosmosVectorEmbeddings(List.of(embedding));
        IndexingPolicy indexing = new IndexingPolicy();
        indexing.setIndexingMode(IndexingMode.CONSISTENT);
        indexing.setIncludedPaths(List.of(new IncludedPath("/*")));
        indexing.setExcludedPaths(List.of(new ExcludedPath("/embedding/*")));
        CosmosVectorIndexSpec vectorIndex = new CosmosVectorIndexSpec();
        vectorIndex.setPath("/embedding");
        vectorIndex.setType(CosmosVectorIndexType.DISK_ANN.toString());
        indexing.setVectorIndexes(List.of(vectorIndex));
        return AzureCosmosDbNoSqlEmbeddingStore.builder()
                .endpoint(Endpoints.require(spec.connection(), "endpoint", "Endpoint"))
                .apiKey(spec.credential())
                .databaseName(Endpoints.require(spec.connection(), "databaseName", "Database"))
                .containerName(collection)
                .partitionKeyPath("/id")
                .cosmosVectorEmbeddingPolicy(policy)
                .indexingPolicy(indexing)
                .build();
    }
}
