package com.platform.application.gitprovider.github;

import com.platform.domain.GitProvider;
import com.platform.githubsync.app.GitHubInstallationResolver;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Locks in the two lookups {@link GitHubInstallationResolverImpl} provides: owner/repo -> both
 * installation id AND organization id in one query (the "avoid a second DB round-trip" requirement
 * driving the org-scoped-GitHub-App feature's call-chain threading), and the reverse
 * installation-id -> organization-id lookup {@code GitHubWebhookController} uses to pick which
 * webhook secret to try first.
 */
class GitHubInstallationResolverImplTest {

    private static final UUID ORG_ID = UUID.randomUUID();

    private ProjectRepository projectRepository;
    private GitHubInstallationResolverImpl resolver;

    @BeforeEach
    void setUp() {
        projectRepository = mock(ProjectRepository.class);
        resolver = new GitHubInstallationResolverImpl(projectRepository);
    }

    @Test
    void resolveReturnsBothInstallationIdAndOrganizationIdFromOneMatch() {
        ProjectEntity project = project("acme", "widgets", 555L, ORG_ID);
        when(projectRepository.findByRepo("acme", "widgets")).thenReturn(List.of(project));

        Optional<GitHubInstallationResolver.InstallationLookup> result = resolver.resolve("acme", "widgets");

        assertThat(result).isPresent();
        assertThat(result.get().installationId()).isEqualTo(555L);
        assertThat(result.get().organizationId()).isEqualTo(ORG_ID);
    }

    @Test
    void resolveSkipsMatchesWithoutAnInstallation() {
        when(projectRepository.findByRepo("acme", "widgets"))
                .thenReturn(List.of(project("acme", "widgets", null, UUID.randomUUID()), project("acme", "widgets", 555L, ORG_ID)));

        assertThat(resolver.resolve("acme", "widgets")).map(GitHubInstallationResolver.InstallationLookup::organizationId).contains(ORG_ID);
    }

    @Test
    void resolveWithMissingOwnerOrRepoIsEmpty() {
        assertThat(resolver.resolve(null, "widgets")).isEmpty();
        assertThat(resolver.resolve("acme", null)).isEmpty();
    }

    @Test
    void resolveIsEmptyWhenNoProjectMatches() {
        when(projectRepository.findByRepo("acme", "widgets")).thenReturn(List.of());

        assertThat(resolver.resolve("acme", "widgets")).isEmpty();
    }

    @Test
    void resolveIsEmptyWhenMatchingProjectHasNoInstallationId() {
        ProjectEntity project = project("acme", "widgets", null, ORG_ID);
        when(projectRepository.findByRepo("acme", "widgets")).thenReturn(List.of(project));

        assertThat(resolver.resolve("acme", "widgets")).isEmpty();
    }

    @Test
    void findOrganizationIdByInstallationIdResolvesTheOwningOrg() {
        ProjectEntity project = project("acme", "widgets", 555L, ORG_ID);
        when(projectRepository.findFirstByGithubInstallationIdOrderByCreatedAtAsc(555L)).thenReturn(Optional.of(project));

        assertThat(resolver.findOrganizationIdByInstallationId(555L)).contains(ORG_ID);
    }

    @Test
    void findOrganizationIdByInstallationIdIsEmptyForUnknownInstallation() {
        when(projectRepository.findFirstByGithubInstallationIdOrderByCreatedAtAsc(999L)).thenReturn(Optional.empty());

        assertThat(resolver.findOrganizationIdByInstallationId(999L)).isEmpty();
    }

    private static ProjectEntity project(String owner, String name, Long installationId, UUID organizationId) {
        return ProjectEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(organizationId)
                .name(name)
                .slug(name.toLowerCase())
                .gitProvider(GitProvider.GITHUB)
                .githubRepoOwner(owner)
                .githubRepoName(name)
                .githubInstallationId(installationId)
                .createdAt(Instant.now())
                .build();
    }
}
