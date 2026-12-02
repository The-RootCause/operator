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

/** Index row of {@code skills/<slug>/SKILL.md} + {@code references/*.md} (V12_4, docs/skills.md). */
@Entity
@Table(name = "skills")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillEntity {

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

    @Column(nullable = false)
    private String description;

    /** Tool slugs from {@code allowed-tools}, in order (JSON array). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "allowed_tools", columnDefinition = "jsonb", nullable = false)
    private JsonNode allowedTools;

    /** Every other frontmatter key, as written (JSON object). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private JsonNode frontmatter;

    @Column(nullable = false)
    private String body;

    /** Reference file name → content (JSON object). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "reference_files", columnDefinition = "jsonb", nullable = false)
    private JsonNode referenceFiles;

    @Column(name = "source_commit_sha")
    private String sourceCommitSha;

    @Column(name = "source_blob_sha")
    private String sourceBlobSha;

    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false, length = 20)
    private SyncStatus syncStatus;

    /** Open pull request proposing a change to this skill (protected environments); null when none. */
    @Column(name = "pending_pr_url", length = 1024)
    private String pendingPrUrl;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
