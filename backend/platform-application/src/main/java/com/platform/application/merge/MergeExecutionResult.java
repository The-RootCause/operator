package com.platform.application.merge;

import java.util.List;

/**
 * Wire-friendly mirror of {@code EnvironmentMergeService.MergeOutcome}'s three variants
 * (platform-github-sync). Redefined here for the same reason as {@link MergePreviewResult}:
 * platform-api never depends on platform-github-sync directly.
 */
public sealed interface MergeExecutionResult
        permits MergeExecutionResult.Succeeded, MergeExecutionResult.Conflict, MergeExecutionResult.PullRequestCreated {

    record Succeeded(String mergeCommitSha) implements MergeExecutionResult {
    }

    record Conflict(List<String> conflictingFiles) implements MergeExecutionResult {
    }

    record PullRequestCreated(int prNumber, String prUrl) implements MergeExecutionResult {
    }
}
