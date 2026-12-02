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
 * A single organization's own GitHub App credentials (one row per org, {@code organization_id}
 * unique) — see {@code V1__init.sql}'s comment on {@code org_github_app_configs} for the full
 * rationale. {@link #encryptedPrivateKey}/{@link #encryptedWebhookSecret} are
 * {@code base64(iv || AES-256-GCM ciphertext)}, the exact same convention {@link
 * EnvironmentVariableEntity#getValue()} uses for {@code is_secret = true} rows — encryption itself
 * is entirely a {@code platform-application}-layer concern (see that module's
 * {@code AesGcmCipher}), never this entity's.
 */
@Entity
@Table(name = "org_github_app_configs")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrgGitHubAppConfigEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "organization_id", nullable = false, unique = true)
    private UUID organizationId;

    @Column(name = "app_id", nullable = false)
    private String appId;

    @Column(name = "encrypted_private_key", nullable = false)
    private String encryptedPrivateKey;

    @Column(name = "encrypted_webhook_secret", nullable = false)
    private String encryptedWebhookSecret;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
