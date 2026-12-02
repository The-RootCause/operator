package com.platform.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.UUID;

/**
 * A named LLM configuration (provider + model + params) that agents reference by id. May be
 * scoped to a single project (usable by every environment within that project) or shared
 * platform-wide when {@code projectId} is null.
 *
 * <p><b>Fallback model chains</b> (added alongside {@code maxRetries}/retry-backoff fields below):
 * {@code fallbackModelConfigId} optionally points at another {@code ModelConfig} in the same
 * project (or another platform-wide default, when {@code projectId} is null on both) to
 * fall back to once this config's primary LLM call has failed {@code maxRetries} times in a row
 * with exponential backoff between attempts. Since the fallback itself can carry its own
 * {@code fallbackModelConfigId}, this forms a chain — "the fallback of the fallback model" — walked
 * by {@code platform-langchain4j}'s {@code ModelFallbackChainResolver} at call time and validated
 * acyclic at save time by {@code platform-application}'s {@code ModelConfigQueryService}. See
 * {@code platform-application/chat/ModelFallbackRetryExecutor}'s class javadoc for the full
 * retry+fallback engine design, including the deliberate scope boundary around a failure that
 * happens after partial tokens have already streamed to the client.
 *
 * <ul>
 *   <li>{@code fallbackModelConfigId} — the next model to try once this one exhausts its retries.
 *       {@code null} means "no fallback — end the turn as an error after the last retry".
 *   <li>{@code maxRetries} — how many total attempts (not "retries after the first" — the literal
 *       attempt count) to make against this specific model before moving to its fallback. Default
 *       {@code 3}, per the feature's explicit spec.
 *   <li>{@code retryInitialDelayMs} — delay before the 2nd attempt against this model. Default
 *       {@code 500}.
 *   <li>{@code retryBackoffMultiplier} — multiplier applied to the delay for each subsequent retry
 *       (exponential backoff: delay before attempt N = {@code retryInitialDelayMs *
 *       retryBackoffMultiplier^(N-2)} for {@code N >= 2}). Default {@code 2.0}.
 * </ul>
 */
public record ModelConfig(
        UUID id,
        UUID projectId,
        Provider provider,
        String modelName,
        JsonNode params,
        UUID apiKeyId,
        UUID fallbackModelConfigId,
        int maxRetries,
        long retryInitialDelayMs,
        double retryBackoffMultiplier,
        String slug
) {

    /**
     * Without a slug (ephemeral/in-memory configs). {@code slug} is the config's portable name,
     * unique per project: git-tracked definitions (agent.yaml {@code model:}, kb.yaml
     * {@code embedding_model:}, function {@code modelConfig}) reference it instead of the id.
     */
    public ModelConfig(UUID id, UUID projectId, Provider provider, String modelName, JsonNode params, UUID apiKeyId,
                       UUID fallbackModelConfigId, int maxRetries, long retryInitialDelayMs, double retryBackoffMultiplier) {
        this(id, projectId, provider, modelName, params, apiKeyId, fallbackModelConfigId, maxRetries, retryInitialDelayMs,
                retryBackoffMultiplier, null);
    }

    public static final int DEFAULT_MAX_RETRIES = 3;
    public static final long DEFAULT_RETRY_INITIAL_DELAY_MS = 500L;
    public static final double DEFAULT_RETRY_BACKOFF_MULTIPLIER = 2.0;
}
