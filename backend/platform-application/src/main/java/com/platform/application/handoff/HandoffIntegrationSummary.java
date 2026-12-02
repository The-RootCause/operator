package com.platform.application.handoff;

import java.time.Instant;
import java.util.UUID;

/**
 * A handoff integration as the API returns it. Never carries the bearer token or the inbound secret
 * (only {@code bearerTokenSet} and the secret's first characters, {@code inboundSecretPrefix}).
 * {@code webhookUrl} is where the handoff service must POST agent events.
 */
public record HandoffIntegrationSummary(
        UUID id,
        UUID projectId,
        String name,
        String baseUrl,
        boolean bearerTokenSet,
        String inboundSecretPrefix,
        String defaultQueueId,
        boolean enabled,
        String webhookUrl,
        Instant createdAt,
        Instant updatedAt) {
}
