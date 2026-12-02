package com.platform.application.org;

import java.time.Instant;
import java.util.UUID;

/**
 * Read/write-response DTO for {@code org_github_app_configs}. Mirrors {@link
 * EnvironmentVariableSummary}'s masking discipline: the real private key PEM and webhook secret
 * are never returned once stored — only whether one is currently configured ({@link
 * #hasPrivateKey}/{@link #hasWebhookSecret}), plus the (non-secret) App id and timestamps. See
 * {@link GitHubAppConfigService}'s javadoc for the "leave unchanged on null" update
 * semantics this shape exists to support.
 */
public record GitHubAppConfigSummary(
        UUID id,
        UUID organizationId,
        String appId,
        boolean hasPrivateKey,
        boolean hasWebhookSecret,
        Instant createdAt,
        Instant updatedAt,
        boolean configured,
        // Whether the platform-wide env-configured App (GITHUB_APP_* + key file) exists. When both
        // this and `configured` are false, GitHub-backed projects aren't available at all.
        boolean platformDefaultConfigured) {

    /**
     * The body for an organization with no App config row: {@code GET} answers 200 with
     * {@code configured: false} rather than a 404, so "not configured" is an ordinary state.
     */
    public static GitHubAppConfigSummary notConfigured(UUID organizationId, boolean platformDefaultConfigured) {
        return new GitHubAppConfigSummary(null, organizationId, null, false, false, null, null, false,
                platformDefaultConfigured);
    }
}
