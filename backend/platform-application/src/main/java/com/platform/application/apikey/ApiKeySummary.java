package com.platform.application.apikey;

import java.time.Instant;
import java.util.UUID;

/**
 * Read DTO for {@code api_keys}. Deliberately omits {@code encryptedValue} and any decrypted
 * plaintext — this record (and every method that produces it) must never carry secret material.
 * {@code scope}/{@code provider} are surfaced as plain strings ({@code enum.name()}) so
 * {@code platform-api} controllers don't need a {@code platform-persistence} dependency;
 * {@code provider} is {@code null} for {@code PLATFORM}-scoped keys.
 */
public record ApiKeySummary(
        UUID id,
        String scope,
        String provider,
        String name,
        String createdByPrincipal,
        Instant lastUsedAt,
        Instant revokedAt) {
}
