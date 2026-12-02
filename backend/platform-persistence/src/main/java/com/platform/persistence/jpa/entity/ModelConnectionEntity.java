package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.UUID;

/**
 * A project-scoped language-model connection (contract v2 §1): one provider account whose enabled
 * models are the {@code model_configs} rows carrying this id. See {@code V4__model_connections.sql}
 * for the credential design ({@code credentialRef} vs. the migration-only {@code legacyApiKeyId}).
 * {@code provider} is a plain string (OPENAI | ANTHROPIC | AZURE_OPENAI | BEDROCK | OPENAI_COMPATIBLE).
 */
@Entity
@Table(name = "model_connections")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModelConnectionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false, length = 30)
    private String provider;

    @Column(nullable = false)
    private String name;

    @Column(name = "credential_ref")
    private String credentialRef;

    @Column(name = "legacy_api_key_id")
    private UUID legacyApiKeyId;

    @Column(name = "base_url")
    private String baseUrl;

    @Column(name = "api_version")
    private String apiVersion;

    @Column
    private String region;

    /** GCP project id (Vertex AI) / watsonx project id. */
    @Column(name = "cloud_project")
    private String cloudProject;

    @Column(name = "max_output_tokens")
    private Integer maxOutputTokens;

    @Column(name = "timeout_seconds")
    private Integer timeoutSeconds;

    @Column
    private Integer retries;

    @Column(name = "fallback_model_config_id")
    private UUID fallbackModelConfigId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "last_test", columnDefinition = "jsonb")
    private JsonNode lastTest;

    /** {@code limits.promptCache}: {@code {"enabled": true, "ttl": "5m"|"1h"}}, null = off (V11_3). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "prompt_cache", columnDefinition = "jsonb")
    private JsonNode promptCache;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
