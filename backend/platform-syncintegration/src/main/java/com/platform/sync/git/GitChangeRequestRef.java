package com.platform.sync.git;

/**
 * A newly opened pull/merge request, as returned by {@link GitProviderPort#openChangeRequest}.
 *
 * @param id           the provider's own identifier for the request — a decimal PR number for
 *                     GitHub/Gitea, an MR IID for GitLab — carried as a {@code String} here since
 *                     the port stays provider-neutral; callers that need an {@code int} (see
 *                     {@code GitWriteService}, preserving {@code ChangeProposalResult.PullRequest}'s
 *                     existing {@code int prNumber} shape) parse it themselves.
 * @param url          a human-navigable URL to the request
 * @param sourceBranch the scratch branch the request was opened from
 */
public record GitChangeRequestRef(String id, String url, String sourceBranch) {
}
