package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code gitea.*}: the single global Gitea bot credential ({@code GiteaProviderAdapter}) and webhook secret.
 * Defaults target the compose-seeded Gitea from a host-run backend.
 *
 * @param baseUrl       {@code base-url} / {@code GITEA_BASE_URL}: REST API host (compose: {@code http://gitea:3000})
 * @param username      {@code username} / {@code GITEA_ADMIN_USERNAME}
 * @param password      {@code password} / {@code GITEA_ADMIN_PASSWORD}
 * @param webUrl        {@code web-url} / {@code GITEA_WEB_URL}: browser-facing web root; unset = {@code baseUrl}
 * @param webhookSecret {@code webhook-secret} / {@code GITEA_WEBHOOK_SECRET}: optional platform-wide HMAC
 *                      secret; blank = none
 */
@Validated
@ConfigurationProperties(prefix = "gitea")
public record GiteaProperties(
        @DefaultValue("http://localhost:23001") String baseUrl,
        @DefaultValue("platform-bot") String username,
        @DefaultValue("CHANGE_ME") String password,
        String webUrl,
        String webhookSecret) {

    public GiteaProperties {
        webUrl = webUrl == null ? baseUrl : webUrl;
        webhookSecret = webhookSecret == null ? "" : webhookSecret;
    }
}
