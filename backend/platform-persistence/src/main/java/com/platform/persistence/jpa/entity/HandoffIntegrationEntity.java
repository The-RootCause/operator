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

/** A project's custom human-handoff service ({@code V8_2__handoff.sql}). Secrets are AES-GCM base64. */
@Entity
@Table(name = "handoff_integrations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HandoffIntegrationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false)
    private String name;

    @Column(name = "base_url", nullable = false)
    private String baseUrl;

    @Column(name = "bearer_token_encrypted")
    private String bearerTokenEncrypted;

    @Column(name = "inbound_secret_encrypted", nullable = false)
    private String inboundSecretEncrypted;

    @Column(name = "inbound_secret_prefix", nullable = false)
    private String inboundSecretPrefix;

    @Column(name = "default_queue_id")
    private String defaultQueueId;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
