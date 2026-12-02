package com.platform.application.config;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code platform.functions.*}: Functions engine limits and worker pool (docs/functions.md,
 * {@code FunctionsConfig}, {@code FunctionPortAdapters}, {@code FunctionHookService}). Env vars are
 * {@code PLATFORM_FUNCTIONS_<KEY>} for the keys declared in {@code application.yml}.
 *
 * @param maxSteps                   {@code max-steps}
 * @param runTimeout                 {@code run-timeout}
 * @param maxTranscriptChars         {@code max-transcript-chars}
 * @param waitTimeout                {@code wait-timeout}: how long a manual run with {@code wait: true} blocks
 * @param workers                    {@code workers}: run threads (values below 1 are treated as 1)
 * @param queueCapacity              {@code queue-capacity}: bounded run queue (values below 1 are treated as 1)
 * @param expressionTimeout          {@code expression-timeout}: per JSONata evaluation
 * @param expressionMaxDepth         {@code expression-max-depth}
 * @param webhookTimeout             {@code webhook-timeout}: webhook step call timeout
 * @param webhookMaxResponseBytes    {@code webhook-max-response-bytes}: webhook step response cap
 * @param turnStartedTimeout         {@code turn-started-timeout}: budget of {@code turn.started} functions
 * @param conversationStartedTimeout {@code conversation-started-timeout}: budget of {@code conversation.started} functions
 */
@Validated
@ConfigurationProperties(prefix = "platform.functions")
public record FunctionsProperties(
        @DefaultValue("50") int maxSteps,
        @DefaultValue("PT5M") Duration runTimeout,
        @DefaultValue("100000") int maxTranscriptChars,
        @DefaultValue("PT60S") Duration waitTimeout,
        @DefaultValue("4") int workers,
        @DefaultValue("200") int queueCapacity,
        @NotNull @DefaultValue("PT2S") Duration expressionTimeout,
        @DefaultValue("200") int expressionMaxDepth,
        @NotNull @DefaultValue("PT15S") Duration webhookTimeout,
        @DefaultValue("1048576") long webhookMaxResponseBytes,
        @DefaultValue("PT5S") Duration turnStartedTimeout,
        @DefaultValue("PT10S") Duration conversationStartedTimeout) {
}
