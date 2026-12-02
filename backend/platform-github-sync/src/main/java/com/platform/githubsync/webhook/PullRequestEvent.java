package com.platform.githubsync.webhook;

/**
 * The fields this module actually needs out of a GitHub {@code pull_request} webhook payload.
 *
 * @param repoOwner {@code repository.owner.login}
 * @param repoName  {@code repository.name}
 * @param number    {@code pull_request.number}
 * @param action    {@code action}, e.g. {@code opened}/{@code synchronize}/{@code closed}
 * @param merged    {@code pull_request.merged}
 * @param mergeable {@code pull_request.mergeable} (nullable — GitHub computes it asynchronously)
 * @param baseRef   {@code pull_request.base.ref}
 * @param headRef   {@code pull_request.head.ref}
 * @param headSha   {@code pull_request.head.sha}
 */
public record PullRequestEvent(
        String repoOwner,
        String repoName,
        int number,
        String action,
        boolean merged,
        Boolean mergeable,
        String baseRef,
        String headRef,
        String headSha
) {
}
