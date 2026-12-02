package com.platform.application.gitprovider.github;

import com.platform.githubsync.app.GitHubInstallationResolver;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * Implements {@code platform-github-sync}'s {@link GitHubInstallationResolver} port: resolves
 * which GitHub App installation (and, in the same lookup, which organization) owns a given
 * repository, backed by {@code projects.github_installation_id}/{@code projects.organization_id}
 * — and the reverse direction, installation id back to organization id, for webhook secret
 * resolution.
 *
 * <p>Both directions are indexed queries ({@code idx_projects_repo_lookup},
 * {@code idx_projects_github_installation_id}); the repo match is case-insensitive.
 */
@Service
public class GitHubInstallationResolverImpl implements GitHubInstallationResolver {

    private final ProjectRepository projectRepository;

    public GitHubInstallationResolverImpl(ProjectRepository projectRepository) {
        this.projectRepository = projectRepository;
    }

    @Override
    public Optional<InstallationLookup> resolve(String repoOwner, String repoName) {
        if (repoOwner == null || repoName == null) {
            return Optional.empty();
        }
        return projectRepository.findByRepo(repoOwner, repoName).stream()
                .filter(p -> p.getGithubInstallationId() != null)
                .findFirst()
                .map(p -> new InstallationLookup(p.getGithubInstallationId(), p.getOrganizationId()));
    }

    @Override
    public Optional<UUID> findOrganizationIdByInstallationId(long installationId) {
        return projectRepository.findFirstByGithubInstallationIdOrderByCreatedAtAsc(installationId)
                .map(ProjectEntity::getOrganizationId);
    }
}
