package com.platform.githubsync.app;

import java.util.UUID;

/**
 * Supplies this platform's {@link GitHubAppCredentials} for a given organization.
 *
 * <p>{@code organizationId} may be {@code null} when no organization context is available at the
 * call site (e.g. a caller acting before any project/org has been resolved yet) — implementations
 * must treat a {@code null} organizationId the same as "no org-specific configuration exists",
 * i.e. resolve straight to the platform-wide default. See {@code OrgAwareGitHubAppCredentialsProvider}
 * (platform-application) for the real org-aware implementation and its fallback policy, and {@link
 * EnvGitHubAppCredentialsProvider} for the org-agnostic, env-var-backed default every org falls
 * back to until it configures its own App.
 */
public interface GitHubAppCredentialsProvider {

    GitHubAppCredentials load(UUID organizationId);
}
