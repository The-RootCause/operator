package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code gitlab.*}: the single global GitLab bot credential ({@code GitLabProviderAdapter}) and webhook secret.
 *
 * @param baseUrl       {@code base-url} / {@code GITLAB_BASE_URL}: REST API host
 * @param token         {@code token} / {@code GITLAB_TOKEN}
 * @param webUrl        {@code web-url} / {@code GITLAB_WEB_URL}: browser-facing web root; unset = {@code baseUrl}
 * @param webhookSecret {@code webhook-secret} / {@code GITLAB_WEBHOOK_SECRET}: optional platform-wide
 *                      {@code X-Gitlab-Token}; blank = none
 */
@Validated
@ConfigurationProperties(prefix = "gitlab")
public record GitLabProperties(
        @DefaultValue("https://gitlab.com") String baseUrl,
        @DefaultValue("CHANGE_ME") String token,
        String webUrl,
        String webhookSecret) {

    public GitLabProperties {
        webUrl = webUrl == null ? baseUrl : webUrl;
        webhookSecret = webhookSecret == null ? "" : webhookSecret;
    }
}
