package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.MetadataField;
import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.integration.EmbeddingStoreFactoryImpl;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.qdrant.QdrantEmbeddingStore;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import io.qdrant.client.grpc.Collections.Distance;
import io.qdrant.client.grpc.Collections.PayloadSchemaType;
import io.qdrant.client.grpc.Collections.VectorParams;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Qdrant (gRPC — the Java client has no REST mode, so {@code url} is the gRPC port, default 6334;
 * https enables TLS). Creates collections with the chosen distance plus keyword payload indexes on
 * {@code knowledgeBaseId}, {@code sourceId}, the round-trip tag and every filterable metadata field.
 */
@Component
public class QdrantAdapter implements VectorStoreAdapter {

    private static final long T = 8_000;
    private final Map<String, QdrantClient> clients = new ConcurrentHashMap<>();

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.QDRANT;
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
    public void reach(VectorDatabaseSpec spec) throws Exception {
        client(spec).healthCheckAsync(Duration.ofMillis(T)).get(T, TimeUnit.MILLISECONDS);
    }

    @Override
    public Optional<Boolean> collectionExists(VectorDatabaseSpec spec, String collection) throws Exception {
        return Optional.of(client(spec).collectionExistsAsync(collection, Duration.ofMillis(T)).get(T, TimeUnit.MILLISECONDS));
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) throws Exception {
        QdrantClient client = client(spec);
        if (create && !client.collectionExistsAsync(collection).get(T, TimeUnit.MILLISECONDS)) {
            Distance distance = switch (spec.similarity() == null ? Similarity.COSINE : spec.similarity()) {
                case COSINE -> Distance.Cosine;
                case DOT_PRODUCT -> Distance.Dot;
                case EUCLIDEAN -> Distance.Euclid;
            };
            client.createCollectionAsync(collection, VectorParams.newBuilder().setSize(dimension).setDistance(distance).build())
                    .get(T, TimeUnit.MILLISECONDS);
            List<String> keyword = new ArrayList<>(List.of("knowledgeBaseId", "sourceId", "platformSample"));
            List<String> integer = new ArrayList<>();
            for (MetadataField f : spec.metadataFields() == null ? List.<MetadataField>of() : spec.metadataFields()) {
                if (f.filterable()) {
                    ("NUMBER".equalsIgnoreCase(f.type()) ? integer : keyword).add(f.name());
                }
            }
            for (String field : keyword) {
                client.createPayloadIndexAsync(collection, field, PayloadSchemaType.Keyword, null, true, null, Duration.ofMillis(T))
                        .get(T, TimeUnit.MILLISECONDS);
            }
            for (String field : integer) {
                client.createPayloadIndexAsync(collection, field, PayloadSchemaType.Integer, null, true, null, Duration.ofMillis(T))
                        .get(T, TimeUnit.MILLISECONDS);
            }
        }
        return new QdrantEmbeddingStore(client, collection, "text_segment");
    }

    private QdrantClient client(VectorDatabaseSpec spec) {
        String url = Endpoints.require(spec.connection(), "url", "Cluster URL");
        String key = url + "|" + Objects.hashCode(spec.credential());
        return clients.computeIfAbsent(key, k -> {
            URI uri = EmbeddingStoreFactoryImpl.parseUrl(url, 6334);
            QdrantGrpcClient.Builder builder = QdrantGrpcClient.newBuilder(uri.getHost(), uri.getPort(), "https".equalsIgnoreCase(uri.getScheme()))
                    .withTimeout(Duration.ofSeconds(30));
            if (spec.credential() != null && !spec.credential().isBlank()) {
                builder.withApiKey(spec.credential());
            }
            return new QdrantClient(builder.build());
        });
    }
}
