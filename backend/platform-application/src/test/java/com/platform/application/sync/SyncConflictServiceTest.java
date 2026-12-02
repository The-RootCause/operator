package com.platform.application.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.SyncConflictEntity;
import com.platform.persistence.jpa.entity.SyncConflictKind;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.SyncConflictRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SyncConflictService#detail} rewired onto {@link GitProviderRegistry}/{@link
 * GitProviderPort} — provider-agnostic for GitHub or Gitea, mirroring the exact guard
 * {@link EnvironmentMergeQueryService#previewMerge}'s own {@code requireGitBackedProject} already
 * applies (see that class's javadoc). GitLab (and any project with no repo linked) still degrades
 * to sha-only sides rather than throwing — the pre-existing, documented behavior this test suite
 * preserves across the multi-provider rewrite.
 */
class SyncConflictServiceTest {

    private static final UUID ENVIRONMENT_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID AGENT_ID = UUID.randomUUID();
    private static final UUID CONFLICT_ID = UUID.randomUUID();

    private SyncConflictRepository syncConflictRepository;
    private EnvironmentRepository environmentRepository;
    private ProjectRepository projectRepository;
    private AgentRepository agentRepository;
    private GitProviderPort githubPort;
    private GitProviderPort giteaPort;
    private SyncConflictService service;

    @BeforeEach
    void setUp() {
        syncConflictRepository = mock(SyncConflictRepository.class);
        environmentRepository = mock(EnvironmentRepository.class);
        projectRepository = mock(ProjectRepository.class);
        agentRepository = mock(AgentRepository.class);
        ToolRepository toolRepository = mock(ToolRepository.class);
        KnowledgeBaseRepository knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        AuditService auditService = mock(AuditService.class);

        githubPort = mock(GitProviderPort.class);
        when(githubPort.provider()).thenReturn(GitProvider.GITHUB);
        giteaPort = mock(GitProviderPort.class);
        when(giteaPort.provider()).thenReturn(GitProvider.GITEA);
        GitProviderRegistry gitProviderRegistry = new GitProviderRegistry(List.of(githubPort, giteaPort));

        service = new SyncConflictService(
                syncConflictRepository, environmentRepository, projectRepository,
                com.platform.application.definition.DefinitionTypesFixture.registry(com.platform.application.definition.DefinitionTypesFixture.repos(
                        agentRepository, toolRepository, knowledgeBaseRepository, null, null, null, null, null, null, null, null, null)),
                gitProviderRegistry, auditService, new ObjectMapper(),
                new com.platform.application.merge.gitless.GitlessConflictService(syncConflictRepository, new ObjectMapper()));
    }

    private SyncConflictEntity conflictEntity() {
        return SyncConflictEntity.builder()
                .id(CONFLICT_ID)
                .environmentId(ENVIRONMENT_ID)
                .entityType("agent")
                .entityId(AGENT_ID)
                .kind(SyncConflictKind.GIT_MERGE_CONFLICT)
                .baseSha("base-sha")
                .oursSha("ours-sha")
                .theirsSha("theirs-sha")
                .status("OPEN")
                .build();
    }

    private EnvironmentEntity environmentEntity() {
        return EnvironmentEntity.builder()
                .id(ENVIRONMENT_ID)
                .projectId(PROJECT_ID)
                .branchName("main")
                .build();
    }

    private ProjectEntity projectEntity(GitProvider provider, String owner, String name) {
        return ProjectEntity.builder()
                .id(PROJECT_ID)
                .organizationId(UUID.randomUUID())
                .gitProvider(provider)
                .githubRepoOwner(owner)
                .githubRepoName(name)
                .build();
    }

    @Test
    void detail_githubProject_resolvesContentAndCommitInfoThroughGitHubPort() {
        when(syncConflictRepository.findById(CONFLICT_ID)).thenReturn(Optional.of(conflictEntity()));
        when(environmentRepository.findById(ENVIRONMENT_ID)).thenReturn(Optional.of(environmentEntity()));
        when(projectRepository.findById(PROJECT_ID))
                .thenReturn(Optional.of(projectEntity(GitProvider.GITHUB, "acme", "widgets")));
        when(agentRepository.findById(AGENT_ID))
                .thenReturn(Optional.of(AgentEntity.builder().id(AGENT_ID).filePath("agents/oracle/agent.yaml").build()));

        GitRepoRef repo = new GitRepoRef("acme", "widgets");
        when(githubPort.getBlobContent(repo, "base-sha")).thenReturn(Optional.of("base content"));
        when(githubPort.getBlobContent(repo, "ours-sha")).thenReturn(Optional.of("ours content"));
        when(githubPort.getBlobContent(repo, "theirs-sha")).thenReturn(Optional.of("theirs content"));
        when(githubPort.findCommitForBlob(repo, "main", "agents/oracle/agent.yaml", "base-sha"))
                .thenReturn(Optional.of(new GitProviderPort.GitCommitInfo("base commit", "Ada", Instant.parse("2026-01-01T00:00:00Z"))));
        when(githubPort.findCommitForBlob(repo, "main", "agents/oracle/agent.yaml", "ours-sha"))
                .thenReturn(Optional.empty());
        when(githubPort.findCommitForBlob(repo, "main", "agents/oracle/agent.yaml", "theirs-sha"))
                .thenReturn(Optional.empty());

        SyncConflictService.ConflictDetail detail = service.detail(CONFLICT_ID);

        assertEquals("base content", detail.base().content());
        assertEquals("base commit", detail.base().commitMessage());
        assertEquals("Ada", detail.base().authorName());
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"), detail.base().committedAt());
        assertEquals("ours content", detail.ours().content());
        assertNull(detail.ours().commitMessage());
        assertEquals("theirs content", detail.theirs().content());
        verify(giteaPort, never()).getBlobContent(any(), any());
    }

    @Test
    void detail_giteaProject_resolvesContentThroughGiteaPort() {
        when(syncConflictRepository.findById(CONFLICT_ID)).thenReturn(Optional.of(conflictEntity()));
        when(environmentRepository.findById(ENVIRONMENT_ID)).thenReturn(Optional.of(environmentEntity()));
        when(projectRepository.findById(PROJECT_ID))
                .thenReturn(Optional.of(projectEntity(GitProvider.GITEA, "platform-bot", "test-repo")));
        when(agentRepository.findById(AGENT_ID))
                .thenReturn(Optional.of(AgentEntity.builder().id(AGENT_ID).filePath("agents/oracle/agent.yaml").build()));

        GitRepoRef repo = new GitRepoRef("platform-bot", "test-repo");
        when(giteaPort.getBlobContent(eq(repo), any())).thenReturn(Optional.of("gitea content"));
        when(giteaPort.findCommitForBlob(eq(repo), eq("main"), eq("agents/oracle/agent.yaml"), any()))
                .thenReturn(Optional.empty());

        SyncConflictService.ConflictDetail detail = service.detail(CONFLICT_ID);

        assertEquals("gitea content", detail.base().content());
        assertEquals("gitea content", detail.ours().content());
        assertEquals("gitea content", detail.theirs().content());
        verify(githubPort, never()).getBlobContent(any(), any());
    }

    @Test
    void detail_unsupportedProvider_degradesToShaOnlySidesWithoutCallingAnyPort() {
        when(syncConflictRepository.findById(CONFLICT_ID)).thenReturn(Optional.of(conflictEntity()));
        when(environmentRepository.findById(ENVIRONMENT_ID)).thenReturn(Optional.of(environmentEntity()));
        when(projectRepository.findById(PROJECT_ID))
                .thenReturn(Optional.of(projectEntity(GitProvider.GITLAB, "acme", "widgets")));

        SyncConflictService.ConflictDetail detail = service.detail(CONFLICT_ID);

        assertEquals("base-sha", detail.base().sha());
        assertNull(detail.base().content());
        assertEquals("ours-sha", detail.ours().sha());
        assertNull(detail.ours().content());
        verify(githubPort, never()).getBlobContent(any(), any());
        verify(giteaPort, never()).getBlobContent(any(), any());
    }

    @Test
    void detail_noRepoLinked_degradesToShaOnlySides() {
        when(syncConflictRepository.findById(CONFLICT_ID)).thenReturn(Optional.of(conflictEntity()));
        when(environmentRepository.findById(ENVIRONMENT_ID)).thenReturn(Optional.of(environmentEntity()));
        when(projectRepository.findById(PROJECT_ID))
                .thenReturn(Optional.of(projectEntity(GitProvider.GITHUB, null, null)));

        SyncConflictService.ConflictDetail detail = service.detail(CONFLICT_ID);

        assertEquals("base-sha", detail.base().sha());
        assertNull(detail.base().content());
    }

    @Test
    void detail_genuineProviderFailure_degradesToNullContentRatherThanThrowing() {
        when(syncConflictRepository.findById(CONFLICT_ID)).thenReturn(Optional.of(conflictEntity()));
        when(environmentRepository.findById(ENVIRONMENT_ID)).thenReturn(Optional.of(environmentEntity()));
        when(projectRepository.findById(PROJECT_ID))
                .thenReturn(Optional.of(projectEntity(GitProvider.GITHUB, "acme", "widgets")));
        when(agentRepository.findById(AGENT_ID))
                .thenReturn(Optional.of(AgentEntity.builder().id(AGENT_ID).filePath("agents/oracle/agent.yaml").build()));

        GitRepoRef repo = new GitRepoRef("acme", "widgets");
        when(githubPort.getBlobContent(eq(repo), any())).thenThrow(new GitProviderException("boom", null));
        when(githubPort.findCommitForBlob(eq(repo), any(), any(), any())).thenThrow(new GitProviderException("boom", null));

        SyncConflictService.ConflictDetail detail = service.detail(CONFLICT_ID);

        assertEquals("base-sha", detail.base().sha());
        assertNull(detail.base().content());
    }

    @Test
    void listOpen_showsAGitlessMergeConflictFromBothSidesLabelledWithItsDirection() {
        // The row lives on the merge SOURCE; the target's list used to be empty.
        UUID source = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        SyncConflictEntity row = SyncConflictEntity.builder()
                .id(UUID.randomUUID()).environmentId(source).targetEnvironmentId(target)
                .entityType("agent").entityId(UUID.randomUUID())
                .kind(SyncConflictKind.GITLESS_MERGE_CONFLICT).status("OPEN")
                .details(new ObjectMapper().createObjectNode().put("slug", "oracle")).build();
        when(syncConflictRepository.findByEnvironmentIdAndStatusIn(eq(source), any())).thenReturn(List.of(row));
        when(syncConflictRepository.findByEnvironmentIdAndStatusIn(eq(target), any())).thenReturn(List.of());
        when(syncConflictRepository.findByTargetEnvironmentIdAndStatusIn(eq(source), any())).thenReturn(List.of());
        when(syncConflictRepository.findByTargetEnvironmentIdAndStatusIn(eq(target), any())).thenReturn(List.of(row));

        List<SyncConflictService.ConflictSummary> fromSource = service.listOpen(source);
        List<SyncConflictService.ConflictSummary> fromTarget = service.listOpen(target);

        assertEquals(1, fromSource.size());
        assertEquals("OUTGOING", fromSource.get(0).direction());
        assertEquals(1, fromTarget.size());
        assertEquals("INCOMING", fromTarget.get(0).direction());
        assertEquals(source, fromTarget.get(0).sourceEnvironmentId());
        assertEquals(target, fromTarget.get(0).targetEnvironmentId());
    }
}
