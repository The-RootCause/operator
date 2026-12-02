package com.platform.domain.integration;

import java.util.Map;

/**
 * Result of testing a vector store / re-ranker connection. {@code message} is always a short,
 * human-readable, credential-free sentence ("Connected to Qdrant 1.12.4 — 3 collections",
 * "401 Unauthorized — check the API key", "Timed out after 10s"); {@code details} is
 * provider-specific (server version, collections, {@code ranking} for re-rankers).
 */
public record ConnectionTestResult(boolean ok, long latencyMs, String message, Map<String, Object> details) {

    public static ConnectionTestResult ok(long latencyMs, String message, Map<String, Object> details) {
        return new ConnectionTestResult(true, latencyMs, message, details == null ? Map.of() : details);
    }

    public static ConnectionTestResult failure(long latencyMs, String message, Map<String, Object> details) {
        return new ConnectionTestResult(false, latencyMs, message, details == null ? Map.of() : details);
    }
}
