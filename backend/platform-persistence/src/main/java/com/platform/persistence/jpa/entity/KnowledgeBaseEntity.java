package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.SyncStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "knowledge_bases")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KnowledgeBaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(nullable = false)
    private String slug;

    @Column(name = "file_path", nullable = false)
    private String filePath;

    @Column(name = "embedding_model_config_id")
    private UUID embeddingModelConfigId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "chunking_config", columnDefinition = "jsonb")
    private JsonNode chunkingConfig;

    @Column(name = "vector_store_ref")
    private String vectorStoreRef;

    @Column(name = "source_commit_sha")
    private String sourceCommitSha;

    @Column(name = "source_blob_sha")
    private String sourceBlobSha;

    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false, length = 20)
    private SyncStatus syncStatus;

    /**
     * URL of the open pull request that proposes a change to this definition (protected
     * environments); null when none. The served fields above only change when that PR is merged and
     * synced (audit #5) — the pending content lives in the PR, never in this row.
     */
    @Column(name = "pending_pr_url", length = 1024)
    private String pendingPrUrl;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * When {@link com.platform.persistence.jpa.repository.KnowledgeBaseRepository}'s owning KB last
     * had a completed reindex pass (content re-fetched + re-embedded) — null until the first
     * reindex ever runs. Distinct from {@code updatedAt}, which also moves on a plain git-sync
     * definition change that touches no source content at all.
     */
    @Column(name = "last_refreshed_at")
    private Instant lastRefreshedAt;

    /**
     * Vector dimension of the embedding model actually used the last time this KB's pgvector
     * table was (re)created — set alongside {@code lastRefreshedAt} on every successful reindex
     * pass ({@code embeddingModel.dimension()} was already computed there to build the
     * {@code PgVectorEmbeddingStore}; this just persists it for display). Null until the first
     * successful reindex.
     */
    @Column(name = "embedding_dimension")
    private Integer embeddingDimension;

    /** {@code vector_database_connections.id}; null = the project's built-in pgvector store (V3). */
    @Column(name = "vector_database_id")
    private UUID vectorDatabaseId;

    /** {@code {topK, minScore, rerankerId, rerankCandidates, rerankKeepTop, rerankMinScore}} — all optional (V3). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "retrieval_config", columnDefinition = "jsonb")
    private JsonNode retrievalConfig;

    /** Set when {@code vectorDatabaseId} changes, cleared by the next successful reindex (V3). */
    @Column(name = "needs_reindex", nullable = false)
    @Builder.Default
    private boolean needsReindex = false;
}
