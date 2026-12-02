package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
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
@Table(name = "sync_conflicts")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SyncConflictEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(name = "entity_type", nullable = false)
    private String entityType;

    @Column(name = "entity_id", nullable = false)
    private UUID entityId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private SyncConflictKind kind;

    @Column(name = "base_sha")
    private String baseSha;

    @Column(name = "ours_sha")
    private String oursSha;

    @Column(name = "theirs_sha")
    private String theirsSha;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "resolution_strategy")
    private String resolutionStrategy;

    @Column(name = "resolved_by")
    private String resolvedBy;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    /** Only for {@link SyncConflictKind#GITLESS_MERGE_CONFLICT}: the merge target environment. */
    @Column(name = "target_environment_id")
    private UUID targetEnvironmentId;

    /**
     * Only for {@link SyncConflictKind#GITLESS_MERGE_CONFLICT}: per-field base/source/target values
     * and, once resolved, the resolution (see {@code GitlessConflictService}).
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private JsonNode details;
}
