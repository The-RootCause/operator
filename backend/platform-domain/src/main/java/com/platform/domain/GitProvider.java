package com.platform.domain;

/**
 * Which git hosting API a {@code Project}'s repository lives on. Stored as
 * {@code projects.git_provider} (see {@code V1__init.sql}) and used to pick the
 * {@code GitProviderPort} implementation ({@code com.platform.sync.git}) the write/sync path
 * talks to for that project — see {@code GitProviderRegistry}.
 *
 * <p>{@link #GITEA} exists purely as a local/self-hosted test target (see
 * {@code infra/docker-compose.yml}'s seeded {@code gitea} service and
 * {@code backend/platform-gitea-sync}) so the full write path — branch, commit, PR — is
 * exercisable end to end without a real GitHub/GitLab account or network access. It is a fully
 * real adapter, not a mock: nothing prevents pointing a real project at a self-hosted Gitea
 * instance in production too.
 */
public enum GitProvider {
    GITHUB,
    GITLAB,
    GITEA,
    /**
     * The platform's own virtual repository for a project without a git host (gitless): one
     * document set per environment in {@code environment_documents}. Never stored in
     * {@code projects.git_provider}; only used to route reads and writes to the gitless adapter.
     */
    GITLESS
}
