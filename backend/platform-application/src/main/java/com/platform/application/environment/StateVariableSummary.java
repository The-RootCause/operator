package com.platform.application.environment;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * Read DTO for {@code state_variable_declarations} — the declarative registry for the
 * {@code {{state.*}}} namespace. See {@link StateVariableService}'s javadoc for how this
 * differs from the runtime {@code conversation_state} table.
 */
public record StateVariableSummary(
        UUID id,
        UUID environmentId,
        String key,
        String type,
        String description,
        JsonNode defaultValue,
        Instant createdAt,
        Instant updatedAt,
        /* Set when the change was proposed as a pull request (protected environment) and is not applied yet. */
        String pendingPrUrl) {

    public StateVariableSummary withPendingPrUrl(String url) {
        return new StateVariableSummary(id, environmentId, key, type, description, defaultValue, createdAt, updatedAt, url);
    }
}
