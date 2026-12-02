package com.platform.langchain4j.integration.adapters;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.platform.domain.integration.MetadataField;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.mongodb.IndexMapping;
import dev.langchain4j.store.embedding.mongodb.MongoDbEmbeddingStore;
import org.bson.Document;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * MongoDB Atlas Vector Search: the credential is the full connection string (it embeds the
 * password); {@code databaseName}; collection + a vector search index {@code <collection>_vector}
 * (created with filter fields for the platform's metadata keys when the wizard creates it).
 */
@Component
public class MongoDbAtlasAdapter implements VectorStoreAdapter {

    private final Map<String, MongoClient> clients = new ConcurrentHashMap<>();

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.MONGODB_ATLAS;
    }

    @Override
    public void reach(VectorDatabaseSpec spec) {
        client(spec).getDatabase(Endpoints.require(spec.connection(), "databaseName", "Database"))
                .runCommand(new Document("ping", 1));
    }

    @Override
    public String normalizeCollection(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]+", "_");
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        Set<String> filterFields = new HashSet<>(List.of("knowledgeBaseId", "sourceId", "platformSample"));
        for (MetadataField f : spec.metadataFields() == null ? List.<MetadataField>of() : spec.metadataFields()) {
            if (f.filterable()) {
                filterFields.add(f.name());
            }
        }
        return MongoDbEmbeddingStore.builder()
                .fromClient(client(spec))
                .databaseName(Endpoints.require(spec.connection(), "databaseName", "Database"))
                .collectionName(collection)
                .indexName(collection + "_vector")
                .createIndex(create)
                .indexMapping(IndexMapping.builder().dimension(dimension).metadataFieldNames(filterFields).build())
                .build();
    }

    static MongoClient client(Map<String, MongoClient> clients, String connectionString) {
        return clients.computeIfAbsent(String.valueOf(Objects.hashCode(connectionString)), k -> MongoClients.create(
                MongoClientSettings.builder()
                        .applyConnectionString(new ConnectionString(connectionString))
                        .applyToClusterSettings(b -> b.serverSelectionTimeout(8, TimeUnit.SECONDS))
                        .applyToSocketSettings(b -> b.connectTimeout(8, TimeUnit.SECONDS))
                        .build()));
    }

    private MongoClient client(VectorDatabaseSpec spec) {
        if (spec.credential() == null || !spec.credential().startsWith("mongodb")) {
            throw new IllegalArgumentException("The credential must be the Atlas connection string (mongodb+srv://…)");
        }
        return client(clients, spec.credential());
    }
}
