package com.platform.githubsync.webhook;

/**
 * The fields this module actually needs out of a GitHub {@code pull_request_review} webhook payload.
 *
 * @param repoOwner   {@code repository.owner.login}
 * @param repoName    {@code repository.name}
 * @param prNumber    {@code pull_request.number}
 * @param action      {@code action}, e.g. {@code submitted}/{@code dismissed}
 * @param reviewState {@code review.state}, e.g. {@code approved}/{@code changes_requested}/{@code commented}
 */
public record PullRequestReviewEvent(
        String repoOwner,
        String repoName,
        int prNumber,
        String action,
        String reviewState
) {
}
