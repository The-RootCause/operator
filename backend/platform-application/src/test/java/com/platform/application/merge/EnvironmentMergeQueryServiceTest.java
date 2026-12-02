package com.platform.application.merge;

import com.platform.application.audit.AuditService;
import com.platform.application.merge.gitless.GitlessDiffResult;
import com.platform.application.merge.gitless.GitlessDiffService;
import com.platform.application.merge.gitless.GitlessMergeService;
import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.githubsync.merge.EnvironmentMergeService;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers {@link EnvironmentMergeQueryService}'s routing decision between the git-backed engine
 * ({@link EnvironmentMergeService}) and the gitless engine ({@link GitlessDiffService}/{@link
 * GitlessMergeService}) — both-gitless routes to the new path, both-git-backed keeps the existing
 * path untouched, and a mixed pair (or a gitless pair with no fork relationship) 400s with a clear
 * message rather than silently falling through to either engine.
 */
class EnvironmentMergeQueryServiceTest {

    private static final UUID SOURCE_ENV_ID = UUID.randomUUID();
    private static final UUID TARGET_ENV_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();

    private EnvironmentRepository environmentRepository;
    private ProjectRepository projectRepository;
    private EnvironmentMergeService environmentMergeService;
    private GitlessDiffService gitlessDiffService;
    private GitlessMergeService gitlessMergeService;
    private AuditService auditService;
    private EnvironmentMergeQueryService service;

    @BeforeEach
    void setUp() {
        environmentRepository = mock(EnvironmentRepository.class);
        projectRepository = mock(ProjectRepository.class);
        environmentMergeService = mock(EnvironmentMergeService.class);
        gitlessDiffService = mock(GitlessDiffService.class);
        gitlessMergeService = mock(GitlessMergeService.class);
        auditService = mock(AuditService.class);

        service = new EnvironmentMergeQueryService(
                environmentRepository, projectRepository, environmentMergeService,
                gitlessDiffService, gitlessMergeService, auditService, com.platform.application.TestProviders.empty());

    }

    private EnvironmentEntity environment(UUID id, UUID projectId) {
        return EnvironmentEntity.builder().id(id).projectId(projectId).name("env").branchName("main")
                .writeMode(WriteMode.DIRECT).protectionLevel("NONE").createdAt(Instant.now()).build();
    }

    private ProjectEntity gitBackedProject() {
        return ProjectEntity.builder().id(PROJECT_ID).organizationId(UUID.randomUUID()).name("p").slug("p")
                .gitProvider(GitProvider.GITHUB).githubRepoOwner("acme").githubRepoName("repo")
                .createdAt(Instant.now()).build();
    }

    private ProjectEntity gitlessProject() {
        return ProjectEntity.builder().id(PROJECT_ID).organizationId(UUID.randomUUID()).name("p").slug("p")
                .gitProvider(GitProvider.GITHUB).githubRepoOwner(null).githubRepoName(null)
                .createdAt(Instant.now()).build();
    }

    private void givenBothEnvironments(ProjectEntity project) {
        when(environmentRepository.findById(SOURCE_ENV_ID)).thenReturn(Optional.of(environment(SOURCE_ENV_ID, PROJECT_ID)));
        when(environmentRepository.findById(TARGET_ENV_ID)).thenReturn(Optional.of(environment(TARGET_ENV_ID, PROJECT_ID)));
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));
    }

    @Test
    void bothGitBackedEnvironmentsUseTheExistingGitMergeEngine() {
        givenBothEnvironments(gitBackedProject());
        when(environmentMergeService.mergePreview(any(GitRef.class), any(GitRef.class)))
                .thenReturn(new EnvironmentMergeService.MergePreview(1, 0, false, true, List.of("agents/oracle/agent.yaml")));

        MergePreviewResult result = service.previewMerge(SOURCE_ENV_ID, TARGET_ENV_ID);

        assertEquals(1, result.aheadBy());
        verify(environmentMergeService).mergePreview(any(GitRef.class), any(GitRef.class));
        verify(gitlessDiffService, never()).diff(any(UUID.class), any(UUID.class));
    }

    @Test
    void bothGitlessEnvironmentsUseTheNewGitlessEngine() {
        givenBothEnvironments(gitlessProject());
        when(gitlessMergeService.preview(SOURCE_ENV_ID, TARGET_ENV_ID)).thenReturn(new GitlessMergeService.GitlessPreview(
                new GitlessDiffResult(SOURCE_ENV_ID, TARGET_ENV_ID, List.of()), 0, 2, List.of()));

        MergePreviewResult result = service.previewMerge(SOURCE_ENV_ID, TARGET_ENV_ID);

        assertEquals(0, result.aheadBy());
        assertEquals(2, result.behindBy(), "the target's own changes are reported, not a hardcoded 0");
        assertFalse(result.diverged(), "only the target changed");
        assertTrue(result.autoMergeable());
        assertEquals(List.of(), result.entries());
        verify(gitlessMergeService).preview(SOURCE_ENV_ID, TARGET_ENV_ID);
        verify(environmentMergeService, never()).mergePreview(any(), any());
    }

    @Test
    void gitlessPreviewEntriesStateTheMergedResultNotTheSourceDefinition() {
        givenBothEnvironments(gitlessProject());
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode target = mapper.createObjectNode().put("slug", "order-specialist")
                .put("description", "PARENT desc").put("instructionsText", "v1");
        com.fasterxml.jackson.databind.node.ObjectNode source = mapper.createObjectNode().put("slug", "order-specialist")
                .put("description", "Order status, shipping and refunds").put("instructionsText", "CHILD: handle orders.");
        com.fasterxml.jackson.databind.node.ObjectNode merged = target.deepCopy().put("instructionsText", "CHILD: handle orders.");
        merged.putObject("tools").putNull("qa-weather");
        com.platform.application.merge.gitless.GitlessEntityDiff modify = new com.platform.application.merge.gitless.GitlessEntityDiff(
                "AGENT",
                com.platform.application.merge.gitless.GitlessDiffAction.MODIFIED, "order-specialist",
                UUID.randomUUID(), UUID.randomUUID(), null, target, source, merged);
        when(gitlessMergeService.preview(SOURCE_ENV_ID, TARGET_ENV_ID)).thenReturn(new GitlessMergeService.GitlessPreview(
                new GitlessDiffResult(SOURCE_ENV_ID, TARGET_ENV_ID, List.of(modify)), 1, 1, List.of()));

        MergePreviewResult result = service.previewMerge(SOURCE_ENV_ID, TARGET_ENV_ID);

        assertEquals(1, result.aheadBy());
        assertEquals(1, result.behindBy());
        assertTrue(result.diverged(), "both sides changed the agent since the merge base");
        assertTrue(result.autoMergeable(), "diverged, but the field-level merge is clean");

        MergePreviewEntry entry = result.entries().get(0);
        assertEquals(List.of("instructionsText", "tools/qa-weather"),
                entry.changes().stream().map(MergePreviewEntry.FieldChange::path).toList(),
                "the kept target description is not a change; the grant is");
    }

    @Test
    void gitlessMergeTargetsAreTheForkParentThenChildren() {
        givenBothEnvironments(gitlessProject());
        java.util.Map<UUID, String> relatives = new java.util.LinkedHashMap<>();
        relatives.put(TARGET_ENV_ID, "PARENT");
        when(gitlessDiffService.forkRelatives(SOURCE_ENV_ID)).thenReturn(relatives);

        assertEquals(List.of(new EnvironmentMergeQueryService.MergeTarget(TARGET_ENV_ID, "PARENT")), service.mergeTargets(SOURCE_ENV_ID));
    }

    @Test
    void mixedGitlessAndGitBackedPairIsRejectedWithAClearMessage() {
        when(environmentRepository.findById(SOURCE_ENV_ID)).thenReturn(Optional.of(environment(SOURCE_ENV_ID, PROJECT_ID)));
        when(environmentRepository.findById(TARGET_ENV_ID)).thenReturn(Optional.of(environment(TARGET_ENV_ID, UUID.randomUUID())));
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(gitlessProject()));
        UUID otherProjectId = environmentRepository.findById(TARGET_ENV_ID).orElseThrow().getProjectId();
        when(projectRepository.findById(otherProjectId)).thenReturn(Optional.of(gitBackedProject()));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.previewMerge(SOURCE_ENV_ID, TARGET_ENV_ID));
        assertTrue(ex.getMessage().contains("not a mix of both"));
        verify(environmentMergeService, never()).mergePreview(any(), any());
        verify(gitlessDiffService, never()).diff(any(UUID.class), any(UUID.class));
    }

    @Test
    void gitlessMergeWithNoForkRelationshipPropagatesAClean400() {
        givenBothEnvironments(gitlessProject());
        when(gitlessMergeService.preview(SOURCE_ENV_ID, TARGET_ENV_ID)).thenThrow(
                new IllegalArgumentException("These two environments have no direct fork relationship"));

        assertThrows(IllegalArgumentException.class, () -> service.previewMerge(SOURCE_ENV_ID, TARGET_ENV_ID));
    }

    @Test
    void gitlessMergeViaPullRequestIsRejected() {
        givenBothEnvironments(gitlessProject());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.executeMerge(SOURCE_ENV_ID, TARGET_ENV_ID, true, "user-1"));
        assertTrue(ex.getMessage().contains("pull-request"));
        verify(gitlessMergeService, never()).merge(any(), any());
    }

    @Test
    void gitlessExecuteMergeSucceedsAndRecordsAuditWithASyntheticMarker() {
        givenBothEnvironments(gitlessProject());
        when(gitlessMergeService.merge(SOURCE_ENV_ID, TARGET_ENV_ID))
                .thenReturn(new GitlessMergeService.GitlessMergeSucceeded(List.of("tool/search (ADDED)"), List.of()));

        MergeExecutionResult result = service.executeMerge(SOURCE_ENV_ID, TARGET_ENV_ID, false, "user-1");

        assertTrue(result instanceof MergeExecutionResult.Succeeded);
        assertTrue(((MergeExecutionResult.Succeeded) result).mergeCommitSha().startsWith("gitless:"));
        verify(auditService).record(any(), eq("user-1"), eq("MERGE"), eq("ENVIRONMENT"), eq(TARGET_ENV_ID),
                any(), any(), any(), any(), any(), any(), eq(TARGET_ENV_ID));
    }

    @Test
    void everyRelationChangeAGitlessMergeAppliesGetsItsOwnAuditRow() {
        // A merge used to change grants / KB links with only the one ENVIRONMENT MERGE row.
        givenBothEnvironments(gitlessProject());
        UUID oracleId = UUID.randomUUID();
        GitlessMergeService.RelationChange linkRemoved = new GitlessMergeService.RelationChange(
                GitlessMergeService.AUDIT_KB_LINKS, oracleId, "oracle",
                java.util.Map.of("handbook", java.util.Map.of()), java.util.Map.of(), List.of());
        when(gitlessMergeService.merge(SOURCE_ENV_ID, TARGET_ENV_ID))
                .thenReturn(new GitlessMergeService.GitlessMergeSucceeded(List.of("agent/oracle (MODIFIED)"), List.of(linkRemoved)));

        service.executeMerge(SOURCE_ENV_ID, TARGET_ENV_ID, false, "user-1");

        org.mockito.ArgumentCaptor<UUID> mergeCorrelation = org.mockito.ArgumentCaptor.forClass(UUID.class);
        verify(auditService).record(any(), eq("user-1"), eq("MERGE"), eq("ENVIRONMENT"), eq(TARGET_ENV_ID),
                any(), any(), any(), mergeCorrelation.capture(), any(), any(), eq(TARGET_ENV_ID));
        org.mockito.ArgumentCaptor<UUID> relationCorrelation = org.mockito.ArgumentCaptor.forClass(UUID.class);
        verify(auditService).record(any(), eq("user-1"), eq("MERGE_APPLY"), eq(GitlessMergeService.AUDIT_KB_LINKS), eq(oracleId),
                any(), any(), any(), relationCorrelation.capture(), org.mockito.ArgumentMatchers.notNull(), any(), eq(TARGET_ENV_ID));
        // Both rows share one correlation id, so the audit log can tie the link change to the merge.
        assertEquals(mergeCorrelation.getValue(), relationCorrelation.getValue());
    }

    private static String eq(String value) {
        return org.mockito.ArgumentMatchers.eq(value);
    }

    private static UUID eq(UUID value) {
        return org.mockito.ArgumentMatchers.eq(value);
    }
}
