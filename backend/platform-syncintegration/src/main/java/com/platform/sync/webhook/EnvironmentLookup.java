package com.platform.sync.webhook;

import com.platform.domain.GitProvider;

import java.util.List;
import java.util.UUID;

/**
 * Resolves a provider + repo + branch (as seen on an incoming push webhook) to the {@code
 * environments} rows tracking it — one per project connected to that repo on that provider.
 * Implemented by {@code platform-application}; this module has no persistence dependency of its own.
 */
public interface EnvironmentLookup {

    List<UUID> findEnvironmentIds(GitProvider provider, String repoOwner, String repoName, String branch);
}
