package com.platform.application.webhook;

/**
 * Result of creating a webhook subscription — carries the plaintext {@code whsec_...} signing
 * secret exactly once ({@code secret}), the same "shown once" pattern as
 * {@code com.platform.application.apikey.RuntimeApiKeyService.IssuedKey}. Unlike that type, this
 * secret IS persisted (reversibly encrypted — see {@code WebhookSubscriptionEntity}'s javadoc),
 * because delivery needs to recover the live plaintext to compute each request's HMAC signature;
 * it is simply never returned by any other read path after this one response.
 */
public record CreatedWebhookSubscription(WebhookSubscriptionSummary summary, String secret) {
}
