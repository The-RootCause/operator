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

import java.time.Instant;
import java.util.UUID;

/**
 * A human-managed, environment-scoped "common variable" — the {@code {{vars.*}}} template
 * namespace a tool (HTTP or JavaScript) resolves against, read-only from a tool's perspective.
 *
 * <p>{@code value} holds plaintext for {@code isSecret == false} rows, and
 * {@code base64(iv || AES-256-GCM ciphertext)} — the same cipher
 * {@code com.platform.application.crypto.AesGcmCipher} uses for {@code api_keys.encrypted_value},
 * just base64-encoded here to fit a {@code text} column instead of {@code bytea} — for
 * {@code isSecret == true} rows. Encryption/decryption is the query-service layer's job
 * ({@code com.platform.application.environment.EnvironmentVariableService}), never this entity's.
 */
@Entity
@Table(name = "environment_variables")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EnvironmentVariableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(nullable = false)
    private String key;

    @Column
    private String value;

    @Column(name = "is_secret", nullable = false)
    private boolean secret;

    /** Type hint from {@code variables.yaml}: string, number, boolean or json (values are text). */
    @Column(nullable = false)
    @Builder.Default
    private String type = "string";

    @Column
    private String description;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
