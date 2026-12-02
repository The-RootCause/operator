package com.platform.sync.webhook;

import com.platform.domain.GitProvider;

import java.util.List;

/**
 * Candidate secrets an inbound Gitea/GitLab push webhook may be signed (Gitea) or authenticated
 * (GitLab) with, for the repo named in the not-yet-verified payload: each connected project's own
 * webhook secret plus the provider's optional platform-wide secret. The repo identity is only a
 * lookup key here; the constant-time comparison against each candidate is the actual
 * authentication, the same reasoning as {@code platform-github-sync}'s
 * {@code GitHubWebhookController} installation-id lookup.
 * Implemented by {@code platform-application}.
 */
public interface GitWebhookSecretResolver {

    List<String> candidateSecrets(GitProvider provider, String repoOwner, String repoName);
}
