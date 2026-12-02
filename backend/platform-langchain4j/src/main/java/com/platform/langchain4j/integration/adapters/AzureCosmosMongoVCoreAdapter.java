package com.platform.langchain4j.integration.adapters;

import com.mongodb.client.MongoClient;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.azure.cosmos.mongo.vcore.AzureCosmosDbMongoVCoreEmbeddingStore;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Azure Cosmos DB for MongoDB vCore: credential = connection string; {@code databaseName}; HNSW index on create. */
@Component
public class AzureCosmosMongoVCoreAdapter implements VectorStoreAdapter {

    private final Map<String, MongoClient> clients = new ConcurrentHashMap<>();

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.AZURE_COSMOS_MONGO_VCORE;
    }

    @Override
    public String normalizeCollection(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]+", "_");
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        if (spec.credential() == null || !spec.credential().startsWith("mongodb")) {
            throw new IllegalArgumentException("The credential must be the Cosmos DB connection string (mongodb+srv://…)");
        }
        return AzureCosmosDbMongoVCoreEmbeddingStore.builder()
                .mongoClient(MongoDbAtlasAdapter.client(clients, spec.credential()))
                .databaseName(Endpoints.require(spec.connection(), "databaseName", "Database"))
                .collectionName(collection)
                .indexName(collection + "_vector")
                .applicationName("agent-platform")
                .createIndex(create)
                .kind("vector-hnsw")
                .dimensions(dimension)
                .build();
    }
}
