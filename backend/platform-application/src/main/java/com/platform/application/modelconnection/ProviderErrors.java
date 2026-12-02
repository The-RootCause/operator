package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.langchain4j.util.NetworkErrors;

import java.util.Optional;

/**
 * Short, UI-safe text for a provider/SDK failure: pulls {@code error.message} out of the JSON body
 * that provider SDKs embed in exception messages (same approach as {@code ModelConnectionTestService}),
 * maps auth failures to "401 invalid key", and caps the length.
 */
final class ProviderErrors {

    private static final int MAX = 240;

    private ProviderErrors() {
    }

    static String humanReadable(Throwable error, ObjectMapper objectMapper) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root
                && (root.getMessage() == null || root.getMessage().isBlank())) {
            root = root.getCause();
        }
        String raw = root.getMessage() == null || root.getMessage().isBlank() ? root.getClass().getSimpleName() : root.getMessage();
        String lower = raw.toLowerCase();
        String simple = root.getClass().getSimpleName();
        if (simple.contains("Authentication") || lower.contains("401") && (lower.contains("key") || lower.contains("auth"))
                || lower.contains("invalid_api_key") || lower.contains("incorrect api key") || lower.contains("invalid x-api-key")) {
            return "The provider rejected this key (401). Check that it's active and has access to this model.";
        }
        if (simple.contains("Timeout") || lower.contains("timed out") || lower.contains("timeout")) {
            return "Timed out waiting for the model.";
        }
        // Transport failures carry no message; never show their class name ("ClosedChannelException").
        Optional<String> network = NetworkErrors.describe(error);
        if (network.isPresent()) {
            return network.get();
        }
        if (NetworkErrors.looksLikeClassName(raw)) {
            return NetworkErrors.UNKNOWN;
        }
        int jsonStart = raw.indexOf('{');
        if (jsonStart >= 0) {
            try {
                JsonNode node = objectMapper.readTree(raw.substring(jsonStart));
                JsonNode err = node.path("error");
                JsonNode message = err.isTextual() ? err : err.isMissingNode() ? node.path("message") : err.path("message");
                if (message.isTextual()) {
                    raw = message.asText();
                }
            } catch (Exception ignored) {
                // not JSON: keep raw
            }
        }
        return raw.length() > MAX ? raw.substring(0, MAX) + "…" : raw;
    }
}
