package com.platform.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A project's OTLP trace destination ({@code V9_1__observability_destinations.sql},
 * {@code V9_2__observability_destination_wizard.sql}). {@code headers} maps header name → AES-GCM
 * base64 ciphertext of the value; {@code settings} holds the preset's non-secret field values plus
 * {@code region}; {@code environmentIds} (uuid strings) restricts export to those environments
 * (empty = all).
 */
@Entity
@Table(name = "observability_destinations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ObservabilityDestinationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String preset;

    @Column(nullable = false)
    private String endpoint;

    @Column(nullable = false)
    private String protocol;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "headers", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, String> headers = new LinkedHashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "settings", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, String> settings = new LinkedHashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "environment_ids", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private List<String> environmentIds = new ArrayList<>();

    /** {@code PASSED} / {@code FAILED}, or null when never tested. */
    @Column(name = "last_test_status")
    private String lastTestStatus;

    @Column(name = "last_test_at")
    private Instant lastTestAt;

    @Column(name = "last_test_http_status")
    private Integer lastTestHttpStatus;

    @Column(name = "last_test_message")
    private String lastTestMessage;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "capture_content", nullable = false)
    private boolean captureContent;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
