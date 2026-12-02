package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.Provider;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Locale;
import java.util.UUID;

@Entity
@Table(name = "model_configs")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModelConfigEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "project_id")
    private UUID projectId;

    /** Portable name, unique per project (V12_1); what git-tracked definitions reference. */
    @Column(name = "slug", nullable = false, length = 120)
    private String slug;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Provider provider;

    @Column(name = "model_name", nullable = false)
    private String modelName;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private JsonNode params;

    @Column(name = "api_key_id")
    private UUID apiKeyId;

    /** See {@link com.platform.domain.ModelConfig}'s javadoc for the fallback-chain/retry design. */
    @Column(name = "fallback_model_config_id")
    private UUID fallbackModelConfigId;

    @Column(name = "max_retries", nullable = false)
    private int maxRetries;

    @Column(name = "retry_initial_delay_ms", nullable = false)
    private long retryInitialDelayMs;

    @Column(name = "retry_backoff_multiplier", nullable = false)
    private double retryBackoffMultiplier;

    /**
     * The language-model connection this row is an enabled model of ({@code V4__model_connections.sql}).
     * Null only for platform-wide configs. Deliberately NOT mirrored on the {@code ModelConfig}
     * domain record (adding a record component would ripple through every constructor call) —
     * {@code platform-application}'s {@code ModelCredentialResolver} reads it from this entity.
     */
    @Column(name = "model_connection_id")
    private UUID modelConnectionId;

    /** {@code DEFAULT_CHAT} | {@code DEFAULT_EMBEDDING} | null — at most one of each per project. */
    @Column(length = 30)
    private String role;

    /** {@code CHAT_TOOLS} | {@code CHAT} | {@code REASONING} | {@code EMBEDDING}. */
    @Column(length = 20)
    private String kind;

    /**
     * Safety net for rows built without a slug (seeders, tests): derived from the model name.
     * Services set a project-unique slug explicitly ({@code ModelConfigRefs.uniqueSlug}).
     */
    @PrePersist
    void defaultSlug() {
        if (slug == null || slug.isBlank()) {
            String base = modelName == null ? "" : modelName.trim().toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
            slug = (base.isEmpty() ? "model" : base) + "-" + UUID.randomUUID().toString().substring(0, 8);
        }
    }
}
