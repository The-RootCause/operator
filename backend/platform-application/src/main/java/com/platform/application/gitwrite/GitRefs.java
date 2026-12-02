package com.platform.application.gitwrite;

import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.sync.git.GitRepoRef;

/**
 * Where an environment's definition files live, for every project: its git host's repository and
 * branch, or — for a gitless project — the platform's own virtual repository
 * ({@link GitProvider#GITLESS}, owner {@value #GITLESS_OWNER}, name = project id, branch = the
 * environment's branch name). Every read/write of definition files goes through this, so the git
 * and gitless paths are one code path (docs/gitless.md).
 */
public final class GitRefs {

    public static final String GITLESS_OWNER = "gitless";

    private GitRefs() {
    }

    public static boolean gitless(ProjectEntity project) {
        return !GitConfigurationGuard.isGitConfigured(project);
    }

    public static GitProvider provider(ProjectEntity project) {
        return gitless(project) ? GitProvider.GITLESS : project.getGitProvider();
    }

    public static GitRepoRef repo(ProjectEntity project) {
        return gitless(project)
                ? new GitRepoRef(GITLESS_OWNER, project.getId().toString())
                : new GitRepoRef(project.getGithubRepoOwner(), project.getGithubRepoName());
    }

    public static GitRef of(ProjectEntity project, EnvironmentEntity environment, String path) {
        GitRepoRef repo = repo(project);
        return new GitRef(provider(project), repo.owner(), repo.name(), environment.getBranchName(), path, null);
    }

    /**
     * Whether an edit is proposed as a pull request: a protected environment of a git-backed project.
     * Every UI definition write (DefinitionWriteService, SkillService, DeclarationChangeService)
     * asks this before writing, which makes it the single gate for protected environments.
     *
     * <p>The virtual repository has no pull requests, so a gitless edit commits directly — and a
     * protected gitless environment refuses it ({@link ProtectedEnvironmentException}, 409
     * {@code ENVIRONMENT_PROTECTED}): it only changes by a merge from another environment
     * ({@code GitlessMergeService}, which writes the documents itself and never comes here).
     */
    public static boolean protectedWrites(ProjectEntity project, EnvironmentEntity environment) {
        if (!environment.isProtected()) {
            return false;
        }
        if (gitless(project)) {
            throw new ProtectedEnvironmentException(environment.getId(), environment.getName());
        }
        return true;
    }
}
