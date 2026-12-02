package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.SyncStatus;
import com.platform.domain.ToolKind;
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
@Table(name = "tools")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ToolEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(nullable = false)
    private String slug;

    @Column(name = "file_path", nullable = false)
    private String filePath;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private ToolKind kind;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "json_schema", columnDefinition = "jsonb")
    private JsonNode jsonSchema;

    private String description;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "implementation_binding", columnDefinition = "jsonb")
    private JsonNode implementationBinding;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "param_bindings", columnDefinition = "jsonb")
    private JsonNode paramBindings;

    @Column(name = "trigger_guidance")
    private String triggerGuidance;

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
