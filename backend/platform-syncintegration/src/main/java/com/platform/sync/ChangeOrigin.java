package com.platform.sync;

import java.util.List;
import java.util.UUID;

/**
 * Describes where a branch update came from, handed by {@code platform-github-sync} to the
 * backend's {@link EnvironmentSyncListener} implementation so it can write the {@code GITHUB}
 * actor audit row (joined to the {@code USER}-actor row written at propose time via
 * {@code correlationId}, when present).
 *
 * @param previousSha      the commit sha the environment pointed at before this update
 * @param changedFilePaths file paths touched between {@code previousSha} and the new head
 * @param correlationId    parsed from a commit-message trailer, if the commit originated from
 *                         this platform's own write path; null otherwise
 * @param isExternal       true if the push did not originate from this platform's own write path
 *                         (e.g. someone committing directly on GitHub, bypassing the UI)
 */
public record ChangeOrigin(
        String previousSha,
        List<String> changedFilePaths,
        UUID correlationId,
        boolean isExternal
) {
}
