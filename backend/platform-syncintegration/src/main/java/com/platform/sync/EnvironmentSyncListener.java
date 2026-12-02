package com.platform.sync;

import java.util.UUID;

/**
 * Implemented by the backend, called by the provider-neutral webhook path
 * ({@code com.platform.sync.webhook.BranchSyncCoordinator}) whenever an environment's branch head
 * moves (a GitHub/Gitea/GitLab push, or a merge). Implementations are expected to re-parse changed
 * files, upsert the corresponding Postgres rows, and write the {@code GITHUB}
 * actor audit row in the same transaction.
 */
public interface EnvironmentSyncListener {

    void onBranchUpdated(UUID environmentId, String newCommitSha, ChangeOrigin origin);

    /**
     * Called instead of {@link #onBranchUpdated} when a push was observed but its changed-file set
     * could not be determined (e.g. a truncated GitLab push payload and no compare API): the
     * implementation should re-read the branch's whole tracked tree. Default: no-op.
     */
    default void onBranchFullResyncRequested(UUID environmentId, String newCommitSha) {
    }
}
