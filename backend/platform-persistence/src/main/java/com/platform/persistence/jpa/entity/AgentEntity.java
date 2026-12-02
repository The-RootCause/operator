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
@Table(name = "agents")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(nullable = false)
    private String slug;

    @Column(name = "file_path", nullable = false)
    private String filePath;

    @Column(nullable = false)
    private String name;

    private String description;

    @Column(name = "instructions_text")
    private String instructionsText;

    @Column(name = "shared_instructions_text")
    private String sharedInstructionsText;

    @Column(name = "guardrails_text")
    private String guardrailsText;

    /** The validated {@code runtime:} block ({@code AgentRuntimeOptions}, canonical form); null = none. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "runtime_options", columnDefinition = "jsonb")
    private JsonNode runtimeOptions;

    @Column(name = "model_config_id")
    private UUID modelConfigId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private JsonNode spec;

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

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Postgres-only per-agent toggle for the built-in {@code request_human_handoff} tool
     * ({@code V8_2__handoff.sql}). Deliberately not in {@link com.platform.domain.Agent} / agent.yaml;
     * read and written through {@code HumanHandoffAgentSettingsService}. Copied on fork / gitless merge.
     */
    @Builder.Default
    @Column(name = "allow_human_handoff", nullable = false)
    private boolean allowHumanHandoff = false;
}
