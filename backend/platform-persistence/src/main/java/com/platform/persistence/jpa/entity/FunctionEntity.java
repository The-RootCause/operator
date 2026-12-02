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

/** Index row of {@code functions/<slug>/function.yaml} (V10_1). */
@Entity
@Table(name = "functions")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FunctionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(nullable = false)
    private String slug;

    @Column(name = "file_path", nullable = false)
    private String filePath;

    private String name;

    private String description;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private JsonNode definition;

    /** JSON array of trigger names ({@code triggers[].on}). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "trigger_types", columnDefinition = "jsonb", nullable = false)
    private JsonNode triggerTypes;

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
}
