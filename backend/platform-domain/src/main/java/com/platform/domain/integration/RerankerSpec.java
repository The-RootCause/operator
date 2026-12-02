package com.platform.domain.integration;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A re-ranker for one environment: provider, {@code model}, extra provider fields ({@code config}:
 * {@code baseUrl}, or {@code url} for CUSTOM_HTTP) and the credential resolved for that environment.
 */
public record RerankerSpec(
        UUID id,
        Instant updatedAt,
        RerankerProvider provider,
        String model,
        Map<String, Object> config,
        String credential) {
}
