package com.platform.application.webhook;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * Enables {@code @Async} for outbound webhook delivery ({@link WebhookAsyncDispatcher}) with a
 * dedicated, bounded executor rather than Spring's default {@code SimpleAsyncTaskExecutor} (which
 * spawns an unbounded thread per task). This is the only {@code @EnableAsync} in the codebase as
 * of this writing - Spring only needs one; don't add a second.
 */
@Configuration
@EnableAsync
public class WebhookAsyncConfig {

    public static final String EXECUTOR_BEAN_NAME = "webhookDeliveryExecutor";

    @Bean(name = EXECUTOR_BEAN_NAME)
    public Executor webhookDeliveryExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(10);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("webhook-delivery-");
        executor.initialize();
        return executor;
    }
}
