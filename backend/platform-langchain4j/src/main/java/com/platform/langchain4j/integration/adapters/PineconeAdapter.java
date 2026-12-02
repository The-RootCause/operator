package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pinecone.PineconeEmbeddingStore;
import dev.langchain4j.store.embedding.pinecone.PineconeServerlessIndexConfig;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;

/**
 * Pinecone (cloud only): API key = credential, index = collection (serverless index created with the
 * chosen cloud/region when the wizard creates it), optional namespace. Cosine.
 */
@Component
public class PineconeAdapter implements VectorStoreAdapter {

    static final String CONTROL_PLANE = "https://api.pinecone.io";
    static final String API_VERSION = "2025-01";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.PINECONE;
    }

    /**
     * Pinecone has no host to TCP-probe (the SDK talks to {@code api.pinecone.io}), so the default
     * {@link Endpoints#tcpProbe} was a no-op and "Reach the cluster" passed in 0 ms with any key. A
     * real control-plane call instead: {@code GET /indexes} authenticates the key and lists the
     * project's indexes, so a wrong key fails here with 401 rather than in a later step.
     */
    @Override
    public void reach(VectorDatabaseSpec spec) throws Exception {
        if (spec.credential() == null || spec.credential().isBlank()) {
            throw new IllegalArgumentException("Pinecone needs an API key");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(CONTROL_PLANE + "/indexes"))
                .timeout(Duration.ofSeconds(8))
                .header("Api-Key", spec.credential())
                .header("X-Pinecone-API-Version", API_VERSION)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new HttpException(response.statusCode(), response.body());
        }
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.lowerDash(name, 45);
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        if (spec.credential() == null || spec.credential().isBlank()) {
            throw new IllegalArgumentException("Pinecone needs an API key");
        }
        var builder = PineconeEmbeddingStore.builder()
                .apiKey(spec.credential())
                .index(collection)
                .nameSpace(Endpoints.str(spec.connection(), "namespace", "default"));
        if (create) {
            builder.createIndex(PineconeServerlessIndexConfig.builder()
                    .cloud(Endpoints.str(spec.connection(), "cloud", "AWS").toUpperCase(Locale.ROOT))
                    .region(Endpoints.str(spec.connection(), "region", "us-east-1"))
                    .dimension(dimension)
                    .build());
        }
        return builder.build();
    }
}
