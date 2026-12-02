package com.platform.application.environment;

import com.platform.application.apikey.ApiKeySummary;
import java.time.Instant;
import java.util.UUID;

/**
 * Read DTO for {@code environment_variables}. {@code value} is the real plaintext for
 * {@code isSecret == false} rows, but deliberately {@code null} for {@code isSecret == true} rows
 * — mirroring how {@link ApiKeySummary} never carries a decrypted secret, a secret variable's real
 * value is never returned from a controller once stored. The resolver used inside tool execution
 * (see {@code com.platform.langchain4j.variables.ToolVariablesPort}) gets the real decrypted value
 * through a separate, non-controller-facing path
 * ({@link EnvironmentVariableService#resolveDecryptedValues}).
 */
public record EnvironmentVariableSummary(
        UUID id,
        UUID environmentId,
        String key,
        String value,
        boolean isSecret,
        Instant createdAt,
        Instant updatedAt,
        /* Declared without a value: a secret copied into a fork (secret values are never copied) or a
           key declared in variables.yaml that has no value in this environment yet. */
        boolean needsValue,
        /* variables.yaml type hint: string, number, boolean or json. */
        String type,
        String description,
        /* Set when the change was proposed as a pull request (protected environment) and is not applied yet. */
        String pendingPrUrl) {

    public EnvironmentVariableSummary withPendingPrUrl(String url) {
        return new EnvironmentVariableSummary(id, environmentId, key, value, isSecret, createdAt, updatedAt, needsValue, type,
                description, url);
    }

    /** A proposed (not yet created) variable has no id. */
    public EnvironmentVariableSummary withoutId() {
        return new EnvironmentVariableSummary(null, environmentId, key, value, isSecret, createdAt, updatedAt, needsValue, type,
                description, pendingPrUrl);
    }
}
