package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.MetadataField;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.integration.EmbeddingStoreFactoryImpl;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.weaviate.WeaviateEmbeddingStore;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Weaviate: {@code url} (scheme/host/port), API key = credential, class = collection (Weaviate class
 * names must start with a capital letter: {@code support-help-center__main} → {@code Support_help_center__main}).
 * Weaviate creates the class on first write; metadata keys must be declared up front, so the
 * platform's own keys plus the declared metadata fields are passed.
 */
@Component
public class WeaviateAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.WEAVIATE;
    }

    /** WeaviateEmbeddingStore 1.20.0-beta30 ignores search filters → the factory filters client-side. */
    @Override
    public boolean supportsMetadataFilter() {
        return false;
    }

    @Override
    public String normalizeCollection(String name) {
        String s = Endpoints.identifier(name, 63, false).replaceFirst("^_+", "");
        return s.isEmpty() ? "Collection" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        URI uri = EmbeddingStoreFactoryImpl.parseUrl(Endpoints.require(spec.connection(), "url", "Cluster URL"), -1);
        List<String> metadataKeys = new ArrayList<>(List.of("knowledgeBaseId", "sourceId", "sourceUri", "platformSample"));
        for (MetadataField f : spec.metadataFields() == null ? List.<MetadataField>of() : spec.metadataFields()) {
            metadataKeys.add(f.name());
        }
        var builder = WeaviateEmbeddingStore.builder()
                .scheme(uri.getScheme())
                .host(uri.getHost())
                .objectClass(collection)
                .avoidDups(false)
                .metadataKeys(metadataKeys);
        if (uri.getPort() > 0) {
            builder.port(uri.getPort());
        }
        if (spec.credential() != null && !spec.credential().isBlank()) {
            builder.apiKey(spec.credential());
        }
        return builder.build();
    }
}
