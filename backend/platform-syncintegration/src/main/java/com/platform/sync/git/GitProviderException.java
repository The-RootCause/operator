package com.platform.sync.git;

/**
 * Thrown by any {@link GitProviderPort} implementation when a call to the underlying git hosting
 * API fails (network error, non-2xx response, auth failure, etc). Provider-neutral counterpart of
 * {@code platform-github-sync}'s {@code GitHubSyncException} — that module's own exception now
 * extends this one so existing {@code catch (GitHubSyncException e)} call sites keep working
 * unchanged while new provider-agnostic code (e.g. {@code GitWriteService}) can catch this
 * supertype without depending on any single provider's module.
 */
public class GitProviderException extends RuntimeException {

    public GitProviderException(String message) {
        super(message);
    }

    public GitProviderException(String message, Throwable cause) {
        super(message, cause);
    }
}
