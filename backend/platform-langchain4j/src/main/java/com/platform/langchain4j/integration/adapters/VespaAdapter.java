package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.vespa.VespaEmbeddingStore;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Vespa: {@code url}, optional mTLS {@code certPath}/{@code keyPath} (files on the backend host);
 * the document type = collection must already be deployed in the Vespa application package (Vespa
 * schemas can't be created through the feed API), so use the wizard's "Use existing" mode.
 * Metadata filters aren't supported by LangChain4j's Vespa store.
 */
@Component
public class VespaAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.VESPA;
    }

    @Override
    public boolean supportsMetadataFilter() {
        return false;
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.identifier(name, 64, true);
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        var builder = VespaEmbeddingStore.builder()
                .url(Endpoints.require(spec.connection(), "url", "Endpoint URL"))
                .namespace(Endpoints.str(spec.connection(), "namespace", "platform"))
                .documentType(collection)
                .clusterName(Endpoints.str(spec.connection(), "clusterName", "content"))
                .rankProfile(Endpoints.str(spec.connection(), "rankProfile", "semantic_similarity"))
                .timeout(Duration.ofSeconds(8))
                .avoidDups(false);
        String cert = Endpoints.str(spec.connection(), "certPath", null);
        if (cert != null) {
            builder.certPath(cert).keyPath(Endpoints.require(spec.connection(), "keyPath", "Key path"));
        }
        return builder.build();
    }
}
