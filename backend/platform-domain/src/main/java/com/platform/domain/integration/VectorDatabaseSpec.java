package com.platform.domain.integration;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Everything needed to build a vector database client for ONE environment: the connection's
 * provider fields ({@code connection}), the credential already resolved for that environment
 * (decrypted secret, may be null), and the index's similarity + metadata fields. The per-environment
 * collection name and the dimension are passed separately. {@code id + updatedAt + credential} form
 * the client cache key (null id = an unsaved draft, never cached).
 */
public record VectorDatabaseSpec(
        UUID id,
        Instant updatedAt,
        VectorDatabaseProvider provider,
        Map<String, Object> connection,
        String credential,
        Similarity similarity,
        List<MetadataField> metadataFields) {

    public static VectorDatabaseSpec builtIn() {
        return new VectorDatabaseSpec(null, null, VectorDatabaseProvider.PGVECTOR_BUILTIN, Map.of(), null, Similarity.COSINE, List.of());
    }

    public boolean isBuiltIn() {
        return provider == VectorDatabaseProvider.PGVECTOR_BUILTIN;
    }
}
