package com.platform.sync.git;

/**
 * A file's current content plus its content-addressed identity at a given ref, as returned by
 * {@link GitProviderPort#getFileContent}. {@code contentSha} is whatever the provider uses to
 * detect "has this file changed since I last read it" — a git blob sha for GitHub/Gitea, GitLab's
 * {@code blob_id} for its Repository Files API — used verbatim as the per-file optimistic
 * concurrency token ({@code baseContentSha}) callers pass back into
 * {@link GitProviderPort#writeFileDirect}/{@link GitProviderPort#commitFileToBranch}.
 */
public record GitFileContent(String content, String contentSha) {
}
