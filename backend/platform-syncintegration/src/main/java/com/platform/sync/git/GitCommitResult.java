package com.platform.sync.git;

/**
 * Outcome of a single-file write ({@link GitProviderPort#writeFileDirect} or
 * {@link GitProviderPort#commitFileToBranch}): the new commit's sha, and the written file's new
 * content-sha (the value a subsequent caller should treat as the new {@code baseContentSha}).
 */
public record GitCommitResult(String commitSha, String contentSha) {
}
