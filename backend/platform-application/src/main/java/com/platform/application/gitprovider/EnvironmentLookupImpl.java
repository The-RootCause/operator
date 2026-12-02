package com.platform.application.gitprovider;

import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.webhook.EnvironmentLookup;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Implements {@code platform-syncintegration}'s {@link EnvironmentLookup} port: resolves a provider +
 * repo + branch (as seen on an incoming push webhook from GitHub, Gitea or GitLab) to every
 * {@code environments} row tracking it — one per project connected to that repo on that provider.
 *
 * <p>The repo match is one indexed query ({@link ProjectRepository#findByRepoOnProvider},
 * {@code idx_projects_repo_lookup}), case-insensitive on owner and name.
 */
@Service
public class EnvironmentLookupImpl implements EnvironmentLookup {

    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;

    public EnvironmentLookupImpl(ProjectRepository projectRepository, EnvironmentRepository environmentRepository) {
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;
    }

    @Override
    public List<UUID> findEnvironmentIds(GitProvider provider, String repoOwner, String repoName, String branch) {
        return matchingProjects(projectRepository, provider, repoOwner, repoName).stream()
                .flatMap(project -> environmentRepository.findByProjectIdAndBranchName(project.getId(), branch).stream())
                .map(EnvironmentEntity::getId)
                .toList();
    }

    /** Projects on {@code provider} whose repo owner/name match (case-insensitively). */
    static List<ProjectEntity> matchingProjects(ProjectRepository projectRepository, GitProvider provider,
                                                String repoOwner, String repoName) {
        if (repoOwner == null || repoName == null) {
            return List.of();
        }
        return projectRepository.findByRepoOnProvider(provider, repoOwner, repoName);
    }
}
