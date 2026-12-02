package com.platform.application.knowledge;

import java.time.Instant;
import java.util.UUID;

/**
 * Lightweight read DTO for the {@code knowledge-bases} list endpoint. {@code KnowledgeBaseEntity}
 * has no separate display-name field (only {@code slug}, matching agents/tools) — {@code name}
 * is the slug itself, kept as its own field so the frontend has a stable "name" key to render
 * without special-casing this one resource type.
 *
 * <p>{@code sourceBlobSha} — see {@link KnowledgeBaseDetail}'s javadoc for why this, not {@code
 * sourceCommitSha}, is the value a caller must round-trip back as {@code baseCommitSha} on a
 * subsequent {@code PUT .../changes}.
 */
public record KnowledgeBaseSummary(
        UUID id,
        String slug,
        String name,
        String syncStatus,
        String sourceCommitSha,
        String sourceBlobSha,
        Instant updatedAt,
        int sourceCount,
        UUID embeddingModelConfigId,
        Instant lastRefreshedAt,
        Integer embeddingDimension,
        UUID vectorDatabaseId,
        String vectorDatabaseName,
        KnowledgeBaseDetail.RetrievalView retrieval,
        boolean needsReindex) {
}
