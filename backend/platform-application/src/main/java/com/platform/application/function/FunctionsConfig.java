package com.platform.application.function;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.config.FunctionsProperties;
import com.platform.application.function.engine.FunctionEngine;
import com.platform.application.function.engine.FunctionLimits;
import com.platform.application.function.engine.FunctionValidator;
import com.platform.application.function.engine.JsonataEvaluator;
import com.platform.application.function.engine.TemplateRenderer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Functions engine beans and limits ({@code platform.functions.*}, bound to {@link FunctionsProperties};
 * docs/functions.md):
 * <ul>
 *   <li>{@code max-steps} (50), {@code run-timeout} (PT5M), {@code max-transcript-chars} (100000);</li>
 *   <li>{@code expression-timeout} (PT2S) and {@code expression-max-depth} (200) bound every JSONata evaluation;</li>
 *   <li>{@code workers} (4) threads with a {@code queue-capacity} (200) bounded queue run the runs;
 *       a full queue rejects (manual: 429 {@code functions_busy}; lifecycle: the run is recorded FAILED);</li>
 *   <li>{@code wait-timeout} (PT60S): how long a manual run with {@code wait: true} blocks.</li>
 * </ul>
 */
@Configuration
public class FunctionsConfig {

    /** Executors are deliberately not beans (an Executor/ScheduledExecutorService bean would displace Spring Boot's auto-configured task executor/scheduler). */
    public record FunctionSettings(FunctionLimits limits, Duration waitTimeout, int workers, int queueCapacity) {
    }

    @Bean
    public FunctionSettings functionSettings(FunctionsProperties properties) {
        return new FunctionSettings(
                new FunctionLimits(properties.maxSteps(), properties.runTimeout(), properties.maxTranscriptChars()),
                properties.waitTimeout(), Math.max(1, properties.workers()), Math.max(1, properties.queueCapacity()));
    }

    @Bean
    public JsonataEvaluator functionJsonataEvaluator(FunctionsProperties properties) {
        return new JsonataEvaluator(properties.expressionTimeout(), properties.expressionMaxDepth());
    }

    @Bean
    public TemplateRenderer functionTemplateRenderer(JsonataEvaluator jsonata) {
        return new TemplateRenderer(jsonata);
    }

    @Bean
    public FunctionValidator functionValidator(JsonataEvaluator jsonata, TemplateRenderer templates) {
        return new FunctionValidator(jsonata, templates);
    }

    @Bean
    public FunctionEngine functionEngine(JsonataEvaluator jsonata, TemplateRenderer templates, FunctionSettings settings,
                                         ObjectMapper objectMapper) {
        return new FunctionEngine(jsonata, templates, settings.limits(), objectMapper);
    }
}
