package com.platform.githubsync.app;

import com.platform.githubsync.GitHubSyncException;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GitHub;

import java.io.IOException;

/**
 * Single funnel from "a repo owner/name" to an installation-token-authenticated {@link GHRepository}
 * handle, used by every other service in this module that needs to talk to a specific repo.
 */
public class GitHubClientFactory {

    private final InstallationTokenProvider tokenProvider;
    private final GitHubInstallationResolver installationResolver;

    public GitHubClientFactory(InstallationTokenProvider tokenProvider, GitHubInstallationResolver installationResolver) {
        this.tokenProvider = tokenProvider;
        this.installationResolver = installationResolver;
    }

    public GHRepository repository(String repoOwner, String repoName) throws IOException {
        GitHubInstallationResolver.InstallationLookup lookup = installationResolver.resolve(repoOwner, repoName)
                .orElseThrow(() -> new GitHubSyncException(
                        "No GitHub App installation registered for " + repoOwner + "/" + repoName));
        GitHub client = tokenProvider.installationClient(lookup.installationId(), lookup.organizationId());
        return client.getRepository(repoOwner + "/" + repoName);
    }
}
