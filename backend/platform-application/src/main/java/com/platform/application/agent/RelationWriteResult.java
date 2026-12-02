package com.platform.application.agent;

import com.platform.application.gitwrite.ChangeProposalResult;

/**
 * Outcome of a relation write (tool grants, KB links, subagent edges, handoff switch) that went
 * through the agent's git change path: {@code value} is the requested state (what is served now for
 * a direct commit / gitless write, what the pull request proposes otherwise), {@code change} says
 * which of the three happened ({@code DirectCommit}, {@code PullRequest}, {@code StaleBase}).
 */
public record RelationWriteResult<T>(T value, ChangeProposalResult change) {

    public boolean applied() {
        return change instanceof ChangeProposalResult.DirectCommit;
    }
}
