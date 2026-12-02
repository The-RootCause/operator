package com.platform.persistence.jpa.repository;

import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.ProjectEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectRepository extends JpaRepository<ProjectEntity, UUID> {

    List<ProjectEntity> findByOrganizationId(UUID organizationId);

    Optional<ProjectEntity> findByOrganizationIdAndSlug(UUID organizationId, String slug);

    /**
     * Projects connected to {@code owner/name} on {@code provider}, matched case-insensitively,
     * oldest first (served by {@code idx_projects_repo_lookup}, V13_3). Callers pass non-null
     * owner/name.
     */
    @Query("select p from ProjectEntity p where lower(p.githubRepoOwner) = lower(:owner)"
            + " and lower(p.githubRepoName) = lower(:name) and p.gitProvider = :provider"
            + " order by p.createdAt, p.id")
    List<ProjectEntity> findByRepoOnProvider(@Param("provider") GitProvider provider,
                                             @Param("owner") String owner, @Param("name") String name);

    /** Projects connected to {@code owner/name} on any provider, case-insensitively, oldest first. */
    @Query("select p from ProjectEntity p where lower(p.githubRepoOwner) = lower(:owner)"
            + " and lower(p.githubRepoName) = lower(:name) order by p.createdAt, p.id")
    List<ProjectEntity> findByRepo(@Param("owner") String owner, @Param("name") String name);

    /** The oldest project bound to a GitHub App installation ({@code idx_projects_github_installation_id}). */
    Optional<ProjectEntity> findFirstByGithubInstallationIdOrderByCreatedAtAsc(Long githubInstallationId);
}
