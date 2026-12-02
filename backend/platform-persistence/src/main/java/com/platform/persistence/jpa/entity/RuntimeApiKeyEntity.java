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
 * A customer-facing key that authenticates inbound calls to the Voiceflow-compatible
 * {@code /v1/stable/conversation/{userId}} endpoint. See {@code V1__init.sql}'s
 * {@code runtime_api_keys} table comment for why this is a separate concept (and a separate,
 * one-way-hashed security model) from {@code api_keys} (outbound provider keys, reversibly
 * encrypted). {@code keyHash} is a SHA-256 hex digest of the full plaintext secret
 * ({@code rtk_live_<32 url-safe chars>}) - the plaintext itself is never stored anywhere.
 */
@Entity
@Table(name = "runtime_api_keys")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RuntimeApiKeyEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false)
    private String name;

    @Column(name = "key_prefix", nullable = false)
    private String keyPrefix;

    @Column(name = "key_hash", nullable = false)
    private String keyHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    /** Last successful authentication, accurate to the minute (writes are throttled); null = never used. */
    @Column(name = "last_used_at")
    private Instant lastUsedAt;
}
