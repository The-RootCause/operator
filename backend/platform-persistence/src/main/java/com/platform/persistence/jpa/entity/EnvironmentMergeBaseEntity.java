package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * The merge base of one definition (by its primary file path) for a gitless fork pair
 * ({@code environment_merge_bases}, V13_2): the canonical document both environments last agreed
 * on — taken at fork time, advanced by every merge.
 */
@Entity
@Table(name = "environment_merge_bases")
@IdClass(EnvironmentMergeBaseEntity.Key.class)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EnvironmentMergeBaseEntity {

    @Id
    @Column(name = "child_environment_id", nullable = false)
    private UUID childEnvironmentId;

    @Id
    @Column(name = "parent_environment_id", nullable = false)
    private UUID parentEnvironmentId;

    @Id
    @Column(nullable = false)
    private String path;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private JsonNode content;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private UUID childEnvironmentId;
        private UUID parentEnvironmentId;
        private String path;
    }
}
