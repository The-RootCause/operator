package com.platform.githubsync.app;

import java.util.Optional;
import java.util.UUID;

/**
 * Resolves which GitHub App installation owns a given repository (and, in the same lookup, which
 * organization that installation belongs to — avoiding a second DB round-trip at every call site
 * that previously only needed the installation id). Implemented by {@code platform-application}
 * (backed by the {@code projects} table) — this module has no persistence dependency of its own.
 */
public interface GitHubInstallationResolver {

    Optional<InstallationLookup> resolve(String repoOwner, String repoName);

    /**
     * The reverse lookup: given a GitHub App installation id (as carried, unauthenticated, in a
     * webhook payload's {@code installation.id} field), which organization owns it — used to pick
     * which webhook secret to try verifying a delivery's signature against. See {@code
     * GitHubWebhookController}'s class javadoc for the full reasoning on why it's safe to use an
     * unauthenticated field for this.
     */
    Optional<UUID> findOrganizationIdByInstallationId(long installationId);

    /**
     * @param installationId the GitHub App installation id that owns the repo
     * @param organizationId the organization that owns the project the repo belongs to
     */
    record InstallationLookup(long installationId, UUID organizationId) {
    }
}
