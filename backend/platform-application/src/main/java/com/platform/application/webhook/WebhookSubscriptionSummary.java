package com.platform.application.webhook;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Read DTO for {@code webhook_subscriptions}. Never carries {@code secret} — the plaintext signing
 * secret is shown to the caller exactly once, at creation time, via {@link CreatedWebhookSubscription};
 * it can never be retrieved again after that (mirrors {@link com.platform.application.environment.EnvironmentVariableSummary}'s
 * masking discipline for a secret-valued row).
 */
public record WebhookSubscriptionSummary(
        UUID id,
        UUID environmentId,
        String url,
        List<String> eventTypes,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt) {
}
