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
 * One delivery attempt (success or failure) of an outbound webhook — see
 * {@code WebhookSubscriptionEntity}. Optional history table: written by
 * {@code com.platform.application.webhook.WebhookAsyncDispatcher} after every attempt, purely for
 * debugging; delivery itself never blocks on, or fails because of, a write to this table.
 */
@Entity
@Table(name = "webhook_subscription_deliveries")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WebhookSubscriptionDeliveryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "webhook_subscription_id", nullable = false)
    private UUID webhookSubscriptionId;

    @Column(name = "event_type", nullable = false)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "request_body", nullable = false, columnDefinition = "jsonb")
    private JsonNode requestBody;

    @Column(name = "response_status")
    private Integer responseStatus;

    @Column
    private String error;

    @Column(name = "delivered_at", nullable = false)
    private Instant deliveredAt;
}
