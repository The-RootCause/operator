package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** {@code vector_database_connections} (V3) — see the migration for the jsonb shapes. */
@Entity
@Table(name = "vector_database_connections")
@Getter
@Setter
public class VectorDatabaseConnectionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false, length = 40)
    private String provider;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String slug;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private JsonNode connection;

    @Column(name = "credential_ref")
    private String credentialRef;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "index_config", columnDefinition = "jsonb", nullable = false)
    private JsonNode indexConfig;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "environment_state", columnDefinition = "jsonb", nullable = false)
    private JsonNode environmentState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "last_test", columnDefinition = "jsonb")
    private JsonNode lastTest;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
