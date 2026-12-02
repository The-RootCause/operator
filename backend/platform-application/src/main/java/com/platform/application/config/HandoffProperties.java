package com.platform.application.config;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code platform.handoff.*}: custom human handoff ({@code HandoffUrlPolicy}, {@code CustomHandoffClient},
 * {@code HandoffRequestBuilder}).
 *
 * @param allowPrivateTargets {@code allow-private-targets} / {@code PLATFORM_HANDOFF_ALLOW_PRIVATE_TARGETS}
 * @param requestTimeout      {@code request-timeout} / {@code PLATFORM_HANDOFF_REQUEST_TIMEOUT}: per outbound call
 * @param maxRetries          {@code max-retries} / {@code PLATFORM_HANDOFF_MAX_RETRIES}: retries on 429/5xx/timeouts
 *                            (negative = 0)
 * @param retryInitialDelay   {@code retry-initial-delay} / {@code PLATFORM_HANDOFF_RETRY_INITIAL_DELAY}: first
 *                            backoff delay, doubled per retry
 * @param transcriptTurns     {@code transcript-turns} / {@code PLATFORM_HANDOFF_TRANSCRIPT_TURNS}: turns sent as
 *                            {@code context.transcript} (negative = 0)
 */
@Validated
@ConfigurationProperties(prefix = "platform.handoff")
public record HandoffProperties(
        @DefaultValue("false") boolean allowPrivateTargets,
        @NotNull @DefaultValue("PT10S") Duration requestTimeout,
        @DefaultValue("3") int maxRetries,
        @DefaultValue("PT0.5S") Duration retryInitialDelay,
        @DefaultValue("20") int transcriptTurns) {
}
