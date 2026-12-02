package com.platform.application.gitwrite;

/**
 * DTO-friendly mirror of {@code platform-syncintegration}'s {@code GitWriteService.WriteResult},
 * returned by {@link GitChangeProposalService} for {@code platform-api}'s controllers to map onto
 * HTTP responses: {@link DirectCommit} &rarr; 200, {@link PullRequest} &rarr; 202 (with the PR URL
 * in the body), {@link StaleBase} &rarr; 409 with {@code {errorCode:"STALE_BASE", ...}}, matching
 * the frontend's expectation.
 */
public sealed interface ChangeProposalResult {

    record DirectCommit(String newCommitSha, String newBlobSha) implements ChangeProposalResult {
    }

    record PullRequest(int prNumber, String prUrl, String branchName) implements ChangeProposalResult {
    }

    record StaleBase(String currentHeadSha, String yourBaseSha) implements ChangeProposalResult {
    }
}
