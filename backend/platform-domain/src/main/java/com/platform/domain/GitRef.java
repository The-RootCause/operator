package com.platform.domain;

/**
 * A location in git: used everywhere something references "a place in a repo" — a config file's
 * canonical source location, a diff target, a webhook payload's changed-file pointer, etc.
 *
 * @param provider  which git hosting API {@code repoOwner}/{@code repoName} live on — lets
 *                  {@code GitWriteService} resolve the right {@code GitProviderPort} straight off
 *                  the write target itself (via {@code GitProviderRegistry}) instead of needing a
 *                  separate parameter threaded through every call site.
 * @param repoOwner the org/user/namespace that owns the repo
 * @param repoName  the repo name
 * @param branch    the branch (an {@code environments.branch_name} value in this platform)
 * @param path      file path within the repo, e.g. {@code agents/support-bot/agent.yaml}
 * @param commitSha the commit sha this reference is pinned to, if any
 */
public record GitRef(
        GitProvider provider,
        String repoOwner,
        String repoName,
        String branch,
        String path,
        String commitSha
) {
}
