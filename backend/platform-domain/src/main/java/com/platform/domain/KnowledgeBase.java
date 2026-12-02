package com.platform.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * A knowledge base definition, materialized from the git-tracked {@code knowledge/<slug>/kb.yaml}
 * file. {@code vectorStoreRef} points at where the actual embeddings live (a pgvector-backed
 * table reused from the same Postgres instance in v1); ingestion/embedding status is tracked
 * separately per-source/per-document via {@code kb_sources}/{@code kb_documents}, which are
 * deliberately Postgres-only and not mirrored here. {@code embeddingDimension} is the vector
 * dimension of the embedding model actually used the last time this KB's pgvector table was
 * (re)created — null until the first successful reindex — recorded purely for display/diagnostics,
 * since pgvector fixes a table's dimension at creation time (see
 * {@code KnowledgeIngestionService}'s javadoc for why an embedding-model change forces a full
 * table rebuild rather than an incremental one).
 *
 * <p>{@code vectorDatabaseId} is the project-scoped vector database connection the KB's vectors live in
 * ({@code null} = the built-in pgvector store, i.e. {@code vectorStoreRef}'s table in the
 * platform's own Postgres); {@code retrievalConfig} holds {@code topK/minScore/rerankerId/
 * rerankTopN/rerankMinScore} (see {@code docs/integrations-contract.md}).
 */
public record KnowledgeBase(
        UUID id,
        UUID environmentId,
        String slug,
        String filePath,
        UUID embeddingModelConfigId,
        JsonNode chunkingConfig,
        String vectorStoreRef,
        String sourceCommitSha,
        String sourceBlobSha,
        SyncStatus syncStatus,
        Instant updatedAt,
        Instant lastRefreshedAt,
        Integer embeddingDimension,
        UUID vectorDatabaseId,
        JsonNode retrievalConfig,
        boolean needsReindex,
        /* URL of the open pull request proposing a change to this knowledge base; null when none. */
        String pendingPrUrl
) {
}
