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
 * An outbound webhook subscription — notifies an external HTTP endpoint about conversation
 * lifecycle events (see {@code com.platform.application.webhook.WebhookEventType}). Deliberately
 * distinct from the {@code webhook_deliveries} table, which back
 * INBOUND GitHub App webhook delivery deduplication, an unrelated feature.
 *
 * <p>{@code secret} holds {@code base64(iv || AES-256-GCM ciphertext)} of the plaintext
 * {@code whsec_...} signing secret — the same cipher/encoding
 * {@code environment_variables.value} uses for {@code is_secret = true} rows (see
 * {@code com.platform.application.crypto.AesGcmCipher}), reversible because delivery needs the
 * live plaintext secret to compute each request's HMAC-SHA256 signature. Encryption/decryption is
 * the query-service layer's job ({@code com.platform.application.webhook.WebhookSubscriptionQueryService}),
 * never this entity's.
 *
 * <p>{@code eventTypes} is a JSON array of wire event-type strings (e.g.
 * {@code ["conversation.started","message.sent"]}), mapped the same way other {@code jsonb}
 * columns in this codebase are (see {@code ModelConfigEntity.params}).
 */
@Entity
@Table(name = "webhook_subscriptions")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WebhookSubscriptionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(nullable = false)
    private String url;

    @Column(nullable = false)
    private String secret;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "event_types", nullable = false, columnDefinition = "jsonb")
    private JsonNode eventTypes;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
