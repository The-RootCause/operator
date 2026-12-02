package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code platform.webhooks.*}: outbound webhook SSRF guard ({@code WebhookUrlPolicy}).
 *
 * @param allowPrivateTargets {@code allow-private-targets} / {@code PLATFORM_WEBHOOKS_ALLOW_PRIVATE_TARGETS}
 */
@Validated
@ConfigurationProperties(prefix = "platform.webhooks")
public record WebhookProperties(@DefaultValue("false") boolean allowPrivateTargets) {
}
