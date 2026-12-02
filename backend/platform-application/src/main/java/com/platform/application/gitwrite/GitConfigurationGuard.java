package com.platform.application.gitwrite;

import com.platform.persistence.jpa.entity.ProjectEntity;

/**
 * Fail-fast guard for every git-write call site that would otherwise call straight into
 * {@code GitProviderPort}/{@code GitWriteService} against a project with no repo connected yet.
 *
 * <p>Every project created through the real product UI today has no git provider configured at
 * all ({@code create-project-drawer.tsx} only collects name/slug — there is no provider/owner/repo
 * field anywhere in the current UI). {@code projects.git_provider} still defaults to {@code GITHUB}
 * with a null {@code github_repo_owner}/{@code github_repo_name} in that state (see
 * {@code backend/CLAUDE.md}'s "Known gotchas" section's last entry), so an unconditional git call
 * against such a project fails deep inside {@code GitHubClientFactory}/{@code GitHubDataApiClient}
 * with an unmapped {@code GitHubSyncException: No GitHub App installation registered for
 * null/null} — an opaque, internals-leaking 500 via {@code GlobalExceptionHandler}'s catch-all,
 * not the clean 400 this codebase reserves for intentional user-facing errors.
 *
 * <p>Deliberately does <b>not</b> restrict to {@link com.platform.domain.GitProvider#GITHUB} the
 * way {@code EnvironmentMergeQueryService.requireGitHubBackedProject} does (that guard is
 * narrower by design — the merge/semantic-diff engine really is GitHub-only, a documented scope
 * limitation). This guard applies the same way regardless of which of the three providers is
 * nominally set on {@link ProjectEntity#getGitProvider()}, since the real failure mode here is "no
 * repo connected", not "wrong provider" — {@code GitProviderRegistry.forProvider(...)} would
 * happily resolve a real adapter for any of the three, it just has nothing to point it at.
 *
 * <p><b>Superseded, for the entity-CRUD/environment-create write paths, by a real gitless
 * capability</b>: {@link #isGitConfigured} is the non-throwing twin of {@link #requireGitConfigured},
 * added so {@code GitChangeProposalService}'s create/edit/delete methods and
 * {@code EnvironmentService.create} can <em>branch</em> on git-configured-or-not instead of
 * always rejecting a gitless project — a gitless project now writes its agent/tool/knowledge-base
 * rows (and forked-environment deep copies) directly to Postgres, with no git call at all, rather
 * than failing with the 400 {@link #requireGitConfigured} still throws everywhere else (e.g.
 * {@code EnvironmentMergeQueryService}'s GitHub-only merge/diff engine, out of scope for the
 * gitless capability — see that class's own javadoc). Both methods share the exact same
 * "owner/name both null" check so the two never drift.
 */
public final class GitConfigurationGuard {

    private GitConfigurationGuard() {
    }

    /**
     * @param action a short, present-tense description of what the caller is about to do (e.g.
     *               {@code "creating additional environments"}), interpolated into the exception
     *               message so it names the actual thing being attempted at each call site.
     * @throws IllegalArgumentException if {@code project} has no repo owner/name set — mapped by
     *                                   {@code GlobalExceptionHandler} to a clean 400.
     */
    public static void requireGitConfigured(ProjectEntity project, String action) {
        if (!isGitConfigured(project)) {
            throw new IllegalArgumentException(
                    "This project has no git repository connected yet — connect one before " + action + ".");
        }
    }

    /**
     * Non-throwing check for a call site that wants to branch into a Postgres-only gitless write
     * path instead of rejecting outright — see this class's javadoc for which call sites do.
     */
    public static boolean isGitConfigured(ProjectEntity project) {
        return project.getGithubRepoOwner() != null && project.getGithubRepoName() != null;
    }
}
