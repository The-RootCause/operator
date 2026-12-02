package com.platform.githubsync;

import com.platform.sync.git.GitProviderException;

/**
 * Unchecked wrapper for failures talking to the GitHub API from anywhere in this module. Services
 * throw this rather than propagating checked {@link java.io.IOException}s from {@code github-api}
 * across their public method boundaries.
 *
 * <p>Extends {@link GitProviderException} so provider-agnostic callers (e.g. {@code GitWriteService}
 * via {@code GitHubProviderAdapter}) can catch the supertype uniformly across all three adapters,
 * while existing {@code catch (GitHubSyncException e)} call sites elsewhere in this module keep
 * working unchanged.
 */
public class GitHubSyncException extends GitProviderException {

    public GitHubSyncException(String message) {
        super(message);
    }

    public GitHubSyncException(String message, Throwable cause) {
        super(message, cause);
    }
}
