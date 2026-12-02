package com.platform.githubsync.provisioning;

import com.platform.githubsync.GitHubSyncException;
import com.platform.githubsync.app.InstallationTokenProvider;
import org.kohsuke.github.GHBranch;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GitHub;

import java.io.IOException;
import java.util.UUID;

/**
 * Creates a new project's GitHub repository from the platform's template repo (the
 * "generate from template" API, {@code POST /repos/{template_owner}/{template_repo}/generate},
 * wrapped by {@code github-api} as {@code GHCreateRepositoryBuilder#fromTemplateRepository}).
 *
 * <p>Returns only the git-side facts of the newly created repo; persisting the corresponding
 * {@code environments} row is the caller's (platform-application's) responsibility.
 */
public class ProjectRepositoryProvisioner {

    private final InstallationTokenProvider tokenProvider;
    private final String templateOwner;
    private final String templateRepo;

    public ProjectRepositoryProvisioner(InstallationTokenProvider tokenProvider, String templateOwner, String templateRepo) {
        this.tokenProvider = tokenProvider;
        this.templateOwner = templateOwner;
        this.templateRepo = templateRepo;
    }

    /**
     * @param installationId the GitHub App installation to provision under
     * @param organizationId the organization provisioning the project, if known at this call site
     *                       — nullable (this provisioning path isn't wired into real project
     *                       creation yet, per this class's own module CLAUDE.md; a {@code null}
     *                       here resolves to the platform-wide default App, same as everywhere
     *                       else {@code organizationId} is nullable in this module)
     * @param newRepoOwner   org/user the new repo should be created under
     * @param newRepoName    name for the new repo
     */
    public ProvisionResult provision(long installationId, UUID organizationId, String newRepoOwner, String newRepoName) {
        try {
            GitHub client = tokenProvider.installationClient(installationId, organizationId);
            GHRepository repo = client.createRepository(newRepoName)
                    .owner(newRepoOwner)
                    .fromTemplateRepository(templateOwner, templateRepo)
                    .create();

            String defaultBranch = repo.getDefaultBranch();
            GHBranch branch = repo.getBranch(defaultBranch);

            return new ProvisionResult(repo.getOwnerName(), repo.getName(), defaultBranch, branch.getSHA1());
        } catch (IOException e) {
            throw new GitHubSyncException(
                    "Failed to provision repository " + newRepoOwner + "/" + newRepoName
                            + " from template " + templateOwner + "/" + templateRepo, e);
        }
    }

    /**
     * @param repoOwner        the owning org/user of the newly created repo (as GitHub returned it —
     *                         may differ in casing from the requested owner)
     * @param repoName         the new repo's name
     * @param defaultBranch    the repo's default branch (this platform's initial {@code main} environment)
     * @param initialCommitSha the sha the default branch points at right after generation
     */
    public record ProvisionResult(String repoOwner, String repoName, String defaultBranch, String initialCommitSha) {
    }
}
