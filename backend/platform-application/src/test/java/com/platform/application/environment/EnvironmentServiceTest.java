package com.platform.application.environment;

import com.platform.application.gitwrite.EnvironmentForkService;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.GitProvider;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Regression coverage for the "environment created with a fake branch name" bug: before this fix,
 * {@link EnvironmentService#create}'s plain (non-fork) path saved an {@code Environment} row
 * with an arbitrary {@code branchName} and never called any {@code GitProviderPort} method at all
 * — a real, reachable gap (not just an artifact of ad-hoc test setup) that any later git-write
 * against that environment (agent/tool/knowledge-base create or edit) would eventually hit as a
 * {@code GitProviderException: ... createFile .../kb.yaml@<branchName>} 500, reproduced live by
 * creating a knowledge base against a real local Gitea instance.
 * {@code GitChangeProposalServiceTest} documents the same "mock every collaborator, no Spring
 * context / embedded Postgres" convention this test follows.
 */
class EnvironmentServiceTest {

    private EnvironmentRepository environmentRepository;
    private ProjectRepository projectRepository;
    private GitProviderPort giteaPort;
    private GitChangeProposalService gitChangeProposalService;
    private EnvironmentForkService environmentForkService;
    private EnvironmentService service;
    private final com.platform.application.TestProviders.Settable<com.platform.application.sync.EnvironmentResyncTrigger> resyncTriggers =
            com.platform.application.TestProviders.settable();

    private static final UUID PROJECT_ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        environmentRepository = mock(EnvironmentRepository.class);
        AgentRepository agentRepository = mock(AgentRepository.class);
        ToolRepository toolRepository = mock(ToolRepository.class);
        KnowledgeBaseRepository knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        projectRepository = mock(ProjectRepository.class);

        giteaPort = mock(GitProviderPort.class);
        when(giteaPort.provider()).thenReturn(GitProvider.GITEA);
        GitProviderRegistry gitProviderRegistry = new GitProviderRegistry(List.of(giteaPort));
        gitChangeProposalService = mock(GitChangeProposalService.class);
        environmentForkService = mock(EnvironmentForkService.class);

        service = new EnvironmentService(
                environmentRepository, agentRepository, toolRepository, knowledgeBaseRepository,
                projectRepository, gitProviderRegistry, gitChangeProposalService,
                environmentForkService, mock(com.platform.persistence.jpa.repository.FunctionRepository.class),
                com.platform.application.TestProviders.empty(), com.platform.application.TestProviders.empty(), resyncTriggers);

        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(ProjectEntity.builder()
                .id(PROJECT_ID)
                .organizationId(UUID.randomUUID())
                .name("KB Test Project")
                .slug("kb-test-project")
                .gitProvider(GitProvider.GITEA)
                .githubRepoOwner("platform-bot")
                .githubRepoName("test-repo")
                .createdAt(Instant.now())
                .build()));
    }

    private static EnvironmentEntity defaultEnvironment() {
        return EnvironmentEntity.builder()
                .id(UUID.randomUUID())
                .projectId(PROJECT_ID)
                .name("main")
                .branchName("main")
                .isDefault(true)
                .isProtected(false)
                .writeMode(WriteMode.DIRECT)
                .protectionLevel("open")
                .createdAt(Instant.now())
                .build();
    }

    @Test
    void plainCreateBranchesFromTheProjectsDefaultEnvironment() {
        when(environmentRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(defaultEnvironment()));
        when(giteaPort.createBranch(any(), eq("feature-x"), eq("main"))).thenReturn("abc123");
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        EnvironmentSummary result = service.create(PROJECT_ID, "Feature X", "feature-x", "DIRECT", null, "user-1");

        // The bug: before this fix, no createBranch call was ever made for the non-fork path, so an
        // environment could be saved with a branchName that had no real backing git ref.
        verify(giteaPort).createBranch(
                eq(new GitRepoRef("platform-bot", "test-repo")), eq("feature-x"), eq("main"));
        assertEquals("abc123", result.headCommitSha());
    }

    @Test
    void forkCreateBranchesFromTheSourceEnvironmentsBranchViaTheProviderAgnosticPort() {
        EnvironmentEntity sourceEnv = EnvironmentEntity.builder()
                .id(UUID.randomUUID())
                .projectId(PROJECT_ID)
                .name("staging")
                .branchName("staging")
                .isDefault(false)
                .isProtected(false)
                .writeMode(WriteMode.DIRECT)
                .protectionLevel("open")
                .createdAt(Instant.now())
                .build();
        when(environmentRepository.findById(sourceEnv.getId())).thenReturn(Optional.of(sourceEnv));
        when(giteaPort.createBranch(any(), eq("staging-fork"), eq("staging"))).thenReturn("def456");
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        EnvironmentSummary result = service.create(
                PROJECT_ID, "Staging Fork", "staging-fork", "DIRECT", sourceEnv.getId(), "user-1");

        // Before this fix, the fork path called GitHubDataApiClient.createBranchFrom directly — a
        // GitHub-only call that would fail outright for a GITEA/GITLAB-provider project. It must now
        // go through the same provider-agnostic GitProviderPort every other git-write path uses.
        verify(giteaPort).createBranch(
                eq(new GitRepoRef("platform-bot", "test-repo")), eq("staging-fork"), eq("staging"));
        assertEquals("def456", result.headCommitSha());
        // The fork's lineage is exposed so the UI only previews mergeable pairs.
        assertEquals(sourceEnv.getId(), result.forkedFromEnvironmentId());
        // The plain (non-fork) path's default-environment lookup must not be consulted when a fork
        // source was explicitly given.
        verify(environmentRepository, never()).findByProjectId(PROJECT_ID);
    }

    @Test
    void forkCreateTriggersAResyncOfTheNewEnvironmentFromItsBranch() {
        com.platform.application.sync.EnvironmentResyncTrigger resyncTrigger =
                mock(com.platform.application.sync.EnvironmentResyncTrigger.class);
        resyncTriggers.set(resyncTrigger);
        EnvironmentEntity sourceEnv = defaultEnvironment();
        UUID newEnvId = UUID.randomUUID();
        when(environmentRepository.findById(sourceEnv.getId())).thenReturn(Optional.of(sourceEnv));
        when(giteaPort.createBranch(any(), eq("main-fork"), eq("main"))).thenReturn("fff999");
        when(environmentRepository.save(any(EnvironmentEntity.class))).thenAnswer(invocation -> {
            EnvironmentEntity saved = invocation.getArgument(0);
            saved.setId(newEnvId);
            return saved;
        });

        service.create(PROJECT_ID, "Main Fork", "main-fork", "DIRECT", sourceEnv.getId(), "user-1");

        verify(resyncTrigger).requestResync(eq(newEnvId), any());
    }

    @Test
    void gitlessCreateDoesNotTriggerAResync() {
        com.platform.application.sync.EnvironmentResyncTrigger resyncTrigger =
                mock(com.platform.application.sync.EnvironmentResyncTrigger.class);
        resyncTriggers.set(resyncTrigger);
        UUID gitlessProjectId = UUID.randomUUID();
        when(projectRepository.findById(gitlessProjectId)).thenReturn(Optional.of(gitlessProject(gitlessProjectId)));
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        try {
            service.create(gitlessProjectId, "Feature", "feature", "DIRECT", null, "user-1");
        } catch (RuntimeException ignored) {
            // only the absence of a resync matters here
        }

        verify(resyncTrigger, never()).requestResync(any(), any());
    }

    @Test
    void duplicateBranchIsABranchNameFieldConflictBeforeAnyGitCall() {
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(defaultEnvironment()));

        com.platform.application.validation.FieldConflictException e = assertThrows(
                com.platform.application.validation.FieldConflictException.class,
                () -> service.create(PROJECT_ID, "Main again", "main", "DIRECT", null, "user-1"));
        assertEquals("branchName", e.field());
        verify(giteaPort, never()).createBranch(any(), any(), any());
        verify(giteaPort, never()).branchHeadCommitSha(any(), any());
        verify(environmentRepository, never()).save(any());
    }

    @Test
    void blankNameOrBranchIsAFieldError() {
        assertEquals("name", assertThrows(com.platform.application.validation.InvalidFieldException.class,
                () -> service.create(PROJECT_ID, " ", "feature-x", "DIRECT", null, "user-1")).field());
        assertEquals("branchName", assertThrows(com.platform.application.validation.InvalidFieldException.class,
                () -> service.create(PROJECT_ID, "Feature X", "", "DIRECT", null, "user-1")).field());
    }

    @Test
    void createThrowsWhenProjectHasNoDefaultEnvironmentToBranchFrom() {
        when(environmentRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of());

        assertThrows(IllegalStateException.class,
                () -> service.create(PROJECT_ID, "Feature X", "feature-x", "DIRECT", null, "user-1"));
    }

    private static ProjectEntity gitlessProject(UUID gitlessProjectId) {
        return ProjectEntity.builder()
                .id(gitlessProjectId)
                .organizationId(UUID.randomUUID())
                .name("Gitless Project")
                .slug("gitless-project")
                .gitProvider(GitProvider.GITHUB)
                .githubRepoOwner(null)
                .githubRepoName(null)
                .createdAt(Instant.now())
                .build();
    }

    @Test
    void createGitlessProjectSucceedsWithoutAnyGitProviderCallAndNullHeadCommitSha() {
        // Supersedes the old guard-throws test at this call site: a gitless project (no
        // githubRepoOwner/githubRepoName — the state every project created through the real UI is
        // in today) now creates a real, Postgres-only environment instead of a clean 400 — see
        // GitConfigurationGuard's javadoc on being "superseded" for this exact call site.
        UUID gitlessProjectId = UUID.randomUUID();
        when(projectRepository.findById(gitlessProjectId)).thenReturn(Optional.of(gitlessProject(gitlessProjectId)));
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        EnvironmentSummary result = service.create(gitlessProjectId, "Feature X", "feature-x", "DIRECT", null, "user-1");

        assertEquals("feature-x", result.branchName());
        assertEquals(null, result.headCommitSha());
        // giteaPort.provider() is invoked once, harmlessly, by GitProviderRegistry's own
        // constructor in setUp() -- assert on the two calls that actually matter instead of a blanket
        // verifyNoInteractions.
        verify(giteaPort, never()).branchHeadCommitSha(any(), any());
        verify(giteaPort, never()).createBranch(any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(environmentForkService);
        // No fork source given -- default-environment lookup (only needed to pick a branch to fork
        // from) must not be consulted either.
        verify(environmentRepository, never()).findByProjectId(gitlessProjectId);
    }

    @Test
    void gitlessCreateWithoutBranchNameDerivesAVirtualOneFromTheName() {
        UUID gitlessProjectId = UUID.randomUUID();
        when(projectRepository.findById(gitlessProjectId)).thenReturn(Optional.of(gitlessProject(gitlessProjectId)));
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        // "staging" is taken, so the derived name gets the first free suffix.
        when(environmentRepository.findByProjectIdAndBranchName(gitlessProjectId, "staging"))
                .thenReturn(Optional.of(defaultEnvironment()));

        assertEquals("feature-refunds", service.create(gitlessProjectId, "Feature: Refunds!", null, "DIRECT", null, "user-1").branchName());
        assertEquals("staging-2", service.create(gitlessProjectId, "Staging", "  ", "DIRECT", null, "user-1").branchName());
        assertEquals("cafe-creme", service.create(gitlessProjectId, "Café Crème", null, "DIRECT", null, "user-1").branchName());
        assertEquals("env", service.create(gitlessProjectId, "???", null, "DIRECT", null, "user-1").branchName());
    }

    @Test
    void gitBackedCreateStillRequiresABranchName() {
        InvalidFieldException e = assertThrows(InvalidFieldException.class,
                () -> service.create(PROJECT_ID, "Feature X", null, "DIRECT", null, "user-1"));
        assertEquals("branchName", e.field());
        verify(giteaPort, never()).createBranch(any(), any(), any());
    }

    @Test
    void createGitlessWithForkSourceDeepCopiesViaEnvironmentForkServiceAndSkipsGitEntirely() {
        UUID gitlessProjectId = UUID.randomUUID();
        when(projectRepository.findById(gitlessProjectId)).thenReturn(Optional.of(gitlessProject(gitlessProjectId)));
        UUID sourceEnvId = UUID.randomUUID();
        EnvironmentEntity sourceEnv = EnvironmentEntity.builder()
                .id(sourceEnvId).projectId(gitlessProjectId).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .createdAt(Instant.now()).build();
        when(environmentRepository.findById(sourceEnvId)).thenReturn(Optional.of(sourceEnv));
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        EnvironmentSummary result = service.create(
                gitlessProjectId, "Staging Fork", "staging-fork", "DIRECT", sourceEnvId, "user-1");

        assertEquals(null, result.headCommitSha());
        verify(giteaPort, never()).branchHeadCommitSha(any(), any());
        verify(giteaPort, never()).createBranch(any(), any(), any());
        verify(environmentForkService).forkGitlessContent(eq(sourceEnvId), any());
        assertEquals(sourceEnvId, result.forkedFromEnvironmentId());
    }

    @Test
    void createGitlessRejectsForkSourceFromADifferentProject() {
        UUID gitlessProjectId = UUID.randomUUID();
        when(projectRepository.findById(gitlessProjectId)).thenReturn(Optional.of(gitlessProject(gitlessProjectId)));
        UUID sourceEnvId = UUID.randomUUID();
        EnvironmentEntity sourceEnvInDifferentProject = EnvironmentEntity.builder()
                .id(sourceEnvId).projectId(UUID.randomUUID()).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .createdAt(Instant.now()).build();
        when(environmentRepository.findById(sourceEnvId)).thenReturn(Optional.of(sourceEnvInDifferentProject));

        assertThrows(IllegalArgumentException.class,
                () -> service.create(gitlessProjectId, "Fork", "fork", "DIRECT", sourceEnvId, "user-1"));

        org.mockito.Mockito.verifyNoInteractions(environmentForkService);
        verify(environmentRepository, never()).save(any(EnvironmentEntity.class));
    }

    @Test
    void createThrowsWhenProjectNotFound() {
        UUID missingProjectId = UUID.randomUUID();
        when(projectRepository.findById(missingProjectId)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class,
                () -> service.create(missingProjectId, "Feature X", "feature-x", "DIRECT", null, "user-1"));
    }

    @Test
    void aForkWhoseBranchAlreadyHasOracleSkipsTheEagerWriteAndLeavesItToTheResync() {
        EnvironmentEntity sourceEnv = defaultEnvironment();
        when(environmentRepository.findById(sourceEnv.getId())).thenReturn(Optional.of(sourceEnv));
        when(giteaPort.createBranch(any(), eq("main-fork"), eq("main"))).thenReturn("fff999");
        when(giteaPort.getFileContent(any(), eq("agents/oracle/agent.yaml"), eq("main-fork")))
                .thenReturn(Optional.of(new com.platform.sync.git.GitFileContent("id: x\n", "blob1")));
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.create(PROJECT_ID, "Main Fork", "main-fork", "DIRECT", sourceEnv.getId(), "user-1");

        // Proposing a second Oracle would only hit a stale base and record a spurious sync conflict.
        verify(gitChangeProposalService, never()).getOrCreateMainAgent(any(), any());
    }

    @Test
    void createEagerlyProvisionsOracleBestEffortAndSurvivesFailure() {
        when(environmentRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(defaultEnvironment()));
        when(giteaPort.createBranch(any(), eq("feature-x"), eq("main"))).thenReturn("abc123");
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(gitChangeProposalService.getOrCreateMainAgent(any(), eq("user-1")))
                .thenThrow(new IllegalStateException("no git provider configured yet"));

        // Must not propagate -- eager Oracle provisioning at environment-creation time is
        // documented best-effort/non-fatal (a fresh environment commonly has no git provider
        // installation yet). The environment must still be created successfully.
        EnvironmentSummary result = service.create(PROJECT_ID, "Feature X", "feature-x", "DIRECT", null, "user-1");

        assertEquals("abc123", result.headCommitSha());
        verify(gitChangeProposalService).getOrCreateMainAgent(any(), eq("user-1"));
    }

    @Test
    void createReflectsSuccessfullyProvisionedOracleOnTheReturnedSummary() {
        when(environmentRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(defaultEnvironment()));
        when(giteaPort.createBranch(any(), eq("feature-x"), eq("main"))).thenReturn("abc123");
        when(environmentRepository.save(any(EnvironmentEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        UUID oracleId = UUID.randomUUID();
        when(gitChangeProposalService.getOrCreateMainAgent(any(), eq("user-1"))).thenReturn(oracleId);

        EnvironmentSummary result = service.create(PROJECT_ID, "Feature X", "feature-x", "DIRECT", null, "user-1");

        assertEquals(oracleId, result.mainAgentId());
    }

    @Test
    void setMainAgentRejectsClearingAnAlreadySetMainAgent() {
        UUID environmentId = UUID.randomUUID();
        UUID currentMainAgentId = UUID.randomUUID();
        EnvironmentEntity environment = EnvironmentEntity.builder()
                .id(environmentId).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .mainAgentId(currentMainAgentId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(environmentId)).thenReturn(Optional.of(environment));

        assertThrows(IllegalArgumentException.class, () -> service.setMainAgent(environmentId, null));
        verify(environmentRepository, never()).save(any(EnvironmentEntity.class));
    }

    @Test
    void setMainAgentRejectsRePointingToADifferentExistingAgent() {
        // Invariant: once set, the main (Oracle) agent is permanent -- re-pointing to a different
        // agent is rejected exactly like clearing it; there is no "admin recovery" path.
        UUID environmentId = UUID.randomUUID();
        UUID currentMainAgentId = UUID.randomUUID();
        UUID newMainAgentId = UUID.randomUUID();
        EnvironmentEntity environment = EnvironmentEntity.builder()
                .id(environmentId).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .mainAgentId(currentMainAgentId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(environmentId)).thenReturn(Optional.of(environment));

        assertThrows(IllegalArgumentException.class, () -> service.setMainAgent(environmentId, newMainAgentId));
        verify(environmentRepository, never()).save(any(EnvironmentEntity.class));
    }

    @Test
    void setMainAgentNoOpsWhenPassedItsOwnCurrentValue() {
        UUID environmentId = UUID.randomUUID();
        UUID currentMainAgentId = UUID.randomUUID();
        EnvironmentEntity environment = EnvironmentEntity.builder()
                .id(environmentId).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .mainAgentId(currentMainAgentId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(environmentId)).thenReturn(Optional.of(environment));

        EnvironmentSummary result = service.setMainAgent(environmentId, currentMainAgentId);

        assertEquals(currentMainAgentId, result.mainAgentId());
        verify(environmentRepository, never()).save(any(EnvironmentEntity.class));
    }

    @Test
    void setMainAgentAllowsFirstTimeSetWhenNoneExistsYet() {
        UUID environmentId = UUID.randomUUID();
        UUID newMainAgentId = UUID.randomUUID();
        EnvironmentEntity environment = EnvironmentEntity.builder()
                .id(environmentId).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .createdAt(Instant.now()).build();
        when(environmentRepository.findById(environmentId)).thenReturn(Optional.of(environment));
        AgentRepository agentRepository = mock(AgentRepository.class);
        // Rebuild the service with a real (non-null-returning) agent lookup for this one test --
        // the shared setUp()'s agentRepository mock is discarded here since setMainAgent needs it.
        service = new EnvironmentService(
                environmentRepository, agentRepository, mock(ToolRepository.class), mock(KnowledgeBaseRepository.class),
                projectRepository, new GitProviderRegistry(List.of(giteaPort)),
                gitChangeProposalService, environmentForkService, mock(com.platform.persistence.jpa.repository.FunctionRepository.class),
                com.platform.application.TestProviders.empty(), com.platform.application.TestProviders.empty(), resyncTriggers);
        AgentEntity newAgent = AgentEntity.builder()
                .id(newMainAgentId).environmentId(environmentId).slug("oracle").filePath("agents/oracle/agent.yaml")
                .name("Oracle").syncStatus(SyncStatus.CLEAN)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(newMainAgentId)).thenReturn(Optional.of(newAgent));
        when(environmentRepository.save(any(EnvironmentEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        EnvironmentSummary result = service.setMainAgent(environmentId, newMainAgentId);

        assertEquals(newMainAgentId, result.mainAgentId());
    }
}
