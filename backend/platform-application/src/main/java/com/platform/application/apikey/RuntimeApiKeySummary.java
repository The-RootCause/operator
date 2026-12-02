package com.platform.application.apikey;

import java.time.Instant;
import java.util.UUID;

/**
 * Read DTO for {@code runtime_api_keys}. Deliberately omits {@code keyHash} and any plaintext -
 * the plaintext secret is only ever surfaced once, in the response to the creation call
 * ({@code RuntimeApiKeyController.CreateRuntimeApiKeyResponse}), and never again after that.
 */
public record RuntimeApiKeySummary(
        UUID id,
        UUID projectId,
        String name,
        String keyPrefix,
        Instant createdAt,
        Instant revokedAt,
        /* Last successful authentication, accurate to the minute; null = never used. */
        Instant lastUsedAt) {
}
