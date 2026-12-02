package com.platform.application.definition;

import com.platform.domain.SyncStatus;
import com.platform.sync.definition.DefinitionKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Consumer;

/** Shared plumbing for the {@link DefinitionType} implementations. */
abstract class AbstractDefinitionType implements DefinitionType {

    protected final Logger log = LoggerFactory.getLogger(getClass());
    protected final DefinitionRepositories repos;
    private final DefinitionKind kind;

    protected AbstractDefinitionType(DefinitionKind kind, DefinitionRepositories repos) {
        this.kind = kind;
        this.repos = repos;
    }

    @Override
    public DefinitionKind kind() {
        return kind;
    }

    /**
     * Audit #5: an open pull request's marker survives a sync that didn't change the file (e.g. a
     * full resync while the PR is still open); a sync that brings new content (the merge) clears it.
     */
    static boolean stillPending(String pendingPrUrl, String storedBlobSha, String parsedBlobSha) {
        return pendingPrUrl != null && storedBlobSha != null && storedBlobSha.equals(parsedBlobSha);
    }

    /** Applies the sync bookkeeping (commit/blob anchor, CLEAN unless a PR is still open). */
    static void markSynced(String pendingPrUrl, String storedBlobSha, String commitSha, String blobSha,
                           Consumer<String> setCommit, Consumer<String> setBlob, Consumer<SyncStatus> setStatus,
                           Consumer<String> setPendingPr) {
        boolean pending = stillPending(pendingPrUrl, storedBlobSha, blobSha);
        setCommit.accept(commitSha);
        setBlob.accept(blobSha);
        setStatus.accept(pending ? SyncStatus.DIRTY : SyncStatus.CLEAN);
        if (!pending) {
            setPendingPr.accept(null);
        }
    }

    /** {@code <tag>:<id>:<blob sha | updated-at millis>} — the environment version id's input line. */
    static String versionLine(String tag, UUID id, String blobSha, Instant updatedAt) {
        String version = blobSha != null && !blobSha.isBlank()
                ? blobSha
                : updatedAt == null ? "-" : Long.toString(updatedAt.toEpochMilli());
        return tag + ":" + id + ":" + version;
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
