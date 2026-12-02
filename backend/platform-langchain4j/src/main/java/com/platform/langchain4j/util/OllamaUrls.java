package com.platform.langchain4j.util;

import java.util.Locale;

/**
 * Ollama is called through its OpenAI-compatible API, which lives under {@code /v1}. Ollama's own
 * documentation (and every Ollama install) presents the server root, {@code http://host:11434}, as
 * "the" URL, so that is what people paste. Unnormalized, the root URL makes discovery answer
 * "Ollama answered 404", and a model config stored as {@code http://localhost:11434} would 404 on
 * every chat call. This normalizes both shapes to the {@code /v1} base.
 */
public final class OllamaUrls {

    public static final String DEFAULT_BASE = "http://localhost:11434/v1";

    private OllamaUrls() {
    }

    /** {@code null}/blank → {@link #DEFAULT_BASE}; a root or {@code /api} URL gets {@code /v1}; {@code …/v1} is kept. */
    public static String openAiBase(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return DEFAULT_BASE;
        }
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/v1")) {
            return trimmed;
        }
        if (lower.endsWith("/api")) {
            trimmed = trimmed.substring(0, trimmed.length() - "/api".length());
        }
        return trimmed + "/v1";
    }
}
