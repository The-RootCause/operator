package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code github.*}: platform-wide GitHub settings. (GitHub App credentials are per organization, in
 * the database — see {@code OrgAwareGitHubAppCredentialsProvider}.)
 *
 * @param webUrl   {@code web-url} / {@code GITHUB_WEB_URL}: browser-facing web root ({@code GitHostUrls});
 *                 set it for GitHub Enterprise Server
 * @param template {@code template.*}: the project-scaffold template repo ({@code ProjectRepositoryProvisioner})
 */
@Validated
@ConfigurationProperties(prefix = "github")
public record GitHubProperties(@DefaultValue("https://github.com") String webUrl, @DefaultValue Template template) {

    /**
     * @param owner {@code owner} / {@code GITHUB_TEMPLATE_OWNER}
     * @param repo  {@code repo} / {@code GITHUB_TEMPLATE_REPO}
     */
    public record Template(@DefaultValue("CHANGE_ME") String owner, @DefaultValue("CHANGE_ME") String repo) {
    }
}
