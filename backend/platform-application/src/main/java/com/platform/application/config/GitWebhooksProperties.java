package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code platform.git-webhooks.*}: Gitea/GitLab push-webhook auto-registration
 * ({@code GitWebhookRegistrationService}, {@code GitWebhookStartupRegistrar}).
 *
 * @param callbackBaseUrl   {@code callback-base-url} / {@code PLATFORM_GIT_WEBHOOK_BASE_URL}: the backend's
 *                          origin as the git host reaches it; blank = don't auto-register
 * @param registerOnStartup {@code register-on-startup} / {@code PLATFORM_GIT_WEBHOOK_REGISTER_ON_STARTUP}:
 *                          re-ensure every Gitea/GitLab project's hook on startup
 */
@Validated
@ConfigurationProperties(prefix = "platform.git-webhooks")
public record GitWebhooksProperties(
        @DefaultValue("http://host.docker.internal:28080") String callbackBaseUrl,
        @DefaultValue("true") boolean registerOnStartup) {
}
