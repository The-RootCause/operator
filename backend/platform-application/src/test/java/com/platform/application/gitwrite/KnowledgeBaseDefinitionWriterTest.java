package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.knowledge.KnowledgeIngestionService;
import com.platform.domain.GitProvider;
import com.platform.domain.Provider;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.ConflictNotificationPort;
import com.platform.sync.serialize.YamlEntitySerializer;
import com.platform.sync.write.GitWriteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.platform.application.gitwrite.GitWriteFixture.ENV_ID;
import static com.platform.application.gitwrite.GitWriteFixture.GITLESS_ENV_ID;
import static com.platform.application.gitwrite.GitWriteFixture.GITLESS_PROJECT_ID;
import static com.platform.application.gitwrite.GitWriteFixture.PROJECT_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Knowledge bases through the shared write path: one per environment, a default embedding model, the
 * reindex a config change needs, deletion through the change path.
 *
 * <p>Exercised as a plain unit ({@link GitWriteFixture}: every persistence/git-write collaborator
 * mocked via Mockito).
 */
class KnowledgeBaseDefinitionWriterTest {

    private GitWriteFixture f;
    private AgentRepository agentRepository;
    private EnvironmentRepository environmentRepository;
    private ConversationRepository conversationRepository;
    private GitWriteService gitWriteService;
    private ConflictNotificationPort conflictNotificationPort;
    private KnowledgeBaseRepository knowledgeBaseRepository;
    private KbSourceRepository kbSourceRepository;
    private ModelConfigRepository modelConfigRepository;
    private KnowledgeIngestionService knowledgeIngestionService;
    private YamlEntitySerializer yamlEntitySerializer;
    private KnowledgeBaseDefinitionWriter service;

    @BeforeEach
    void setUp() {
        f = new GitWriteFixture();
        agentRepository = f.agentRepository;
        environmentRepository = f.environmentRepository;
        conversationRepository = f.conversationRepository;
        gitWriteService = f.gitWriteService;
        conflictNotificationPort = f.conflictNotificationPort;
        knowledgeBaseRepository = f.knowledgeBaseRepository;
        kbSourceRepository = f.kbSourceRepository;
        modelConfigRepository = f.modelConfigRepository;
        knowledgeIngestionService = f.knowledgeIngestionService;
        yamlEntitySerializer = f.yamlEntitySerializer;
        service = f.knowledgeBases;
    }

    /** Git mode: deleting a knowledge base removes kb.yaml through the change path, then the row. */
    @Test
    void deleteKnowledgeBase_git_removesTheFileThenTheRow() {
        UUID kbId = UUID.randomUUID();
        KnowledgeBaseEntity kb = KnowledgeBaseEntity.builder().id(kbId).environmentId(ENV_ID).slug("faq")
                .filePath("knowledge/faq/kb.yaml").sourceBlobSha("blob-kb").syncStatus(SyncStatus.CLEAN).build();
        when(knowledgeBaseRepository.findById(kbId)).thenReturn(Optional.of(kb));
        when(gitWriteService.deleteFile(any())).thenReturn(new GitWriteService.DirectCommitResult("commit-9", null));

        ChangeProposalResult result = service.deleteKnowledgeBase(ENV_ID, kbId, "user-1");

        assertEquals(new ChangeProposalResult.DirectCommit("commit-9", null), result);
        org.mockito.ArgumentCaptor<GitWriteService.DeleteChangeCommand> command =
                org.mockito.ArgumentCaptor.forClass(GitWriteService.DeleteChangeCommand.class);
        verify(gitWriteService).deleteFile(command.capture());
        assertEquals("knowledge/faq/kb.yaml", command.getValue().target().path());
        assertEquals("blob-kb", command.getValue().baseBlobSha());
        verify(knowledgeBaseRepository).deleteById(kbId);
    }

    /** Git mode, protected environment: the deletion is a pull request; the KB keeps serving, marked pending. */
    @Test
    void deleteKnowledgeBase_git_pullRequestKeepsTheRowPending() {
        UUID kbId = UUID.randomUUID();
        KnowledgeBaseEntity kb = KnowledgeBaseEntity.builder().id(kbId).environmentId(ENV_ID).slug("faq")
                .filePath("knowledge/faq/kb.yaml").sourceBlobSha("blob-kb").syncStatus(SyncStatus.CLEAN).build();
        when(knowledgeBaseRepository.findById(kbId)).thenReturn(Optional.of(kb));
        when(gitWriteService.deleteFile(any())).thenReturn(new GitWriteService.PullRequestResult(7, "https://git.example.test/pr/7", "sync/x"));

        ChangeProposalResult result = service.deleteKnowledgeBase(ENV_ID, kbId, "user-1");

        assertEquals(new ChangeProposalResult.PullRequest(7, "https://git.example.test/pr/7", "sync/x"), result);
        verify(knowledgeBaseRepository, never()).deleteById(any());
        assertEquals(SyncStatus.DIRTY, kb.getSyncStatus());
        assertEquals("https://git.example.test/pr/7", kb.getPendingPrUrl());
    }

    @Test
    void proposeNewKnowledgeBase_defaultsEmbeddingModelWhenNotSpecified() {
        UUID modelConfigId = UUID.randomUUID();
        ModelConfigEntity embeddingCapable = ModelConfigEntity.builder()
                .id(modelConfigId).projectId(PROJECT_ID).provider(Provider.OPENAI).modelName("text-embedding-3-small")
                .maxRetries(3).retryInitialDelayMs(500).retryBackoffMultiplier(2.0).build();
        when(modelConfigRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(embeddingCapable));
        when(knowledgeBaseRepository.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("commit-sha-kb1", "blob-sha-kb1"));

        GitChangeProposalService.NewKnowledgeBaseInput input =
                new GitChangeProposalService.NewKnowledgeBaseInput("Docs", null, null);

        service.proposeNewKnowledgeBase(ENV_ID, input, "user-1");

        // A DirectCommit result now saves twice: once for the initial DIRTY-placeholder insert,
        // once more to anchor sourceCommitSha/sourceBlobSha/syncStatus=CLEAN (the fix under test in
        // proposeNewKnowledgeBase_anchorsCommitShaAndFlipsCleanOnDirectCommit below) -- both rows
        // carry the same embeddingModelConfigId, so asserting on either capture is equivalent here.
        org.mockito.ArgumentCaptor<KnowledgeBaseEntity> captor = org.mockito.ArgumentCaptor.forClass(KnowledgeBaseEntity.class);
        verify(knowledgeBaseRepository, times(2)).save(captor.capture());
        assertEquals(modelConfigId, captor.getValue().getEmbeddingModelConfigId());
    }

    @Test
    void proposeNewKnowledgeBase_respectsExplicitEmbeddingModelConfigId() {
        UUID explicitId = UUID.randomUUID();
        UUID otherAvailableId = UUID.randomUUID();
        ModelConfigEntity other = ModelConfigEntity.builder()
                .id(otherAvailableId).projectId(PROJECT_ID).provider(Provider.OLLAMA).modelName("nomic-embed-text")
                .maxRetries(3).retryInitialDelayMs(500).retryBackoffMultiplier(2.0).build();
        when(modelConfigRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(other));
        when(knowledgeBaseRepository.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c", "b"));

        GitChangeProposalService.NewKnowledgeBaseInput input =
                new GitChangeProposalService.NewKnowledgeBaseInput("Docs", explicitId.toString(), null);

        service.proposeNewKnowledgeBase(ENV_ID, input, "user-1");

        // Two saves for a DirectCommit result -- see the comment on
        // proposeNewKnowledgeBase_defaultsEmbeddingModelWhenNotSpecified above.
        org.mockito.ArgumentCaptor<KnowledgeBaseEntity> captor = org.mockito.ArgumentCaptor.forClass(KnowledgeBaseEntity.class);
        verify(knowledgeBaseRepository, times(2)).save(captor.capture());
        // The explicit ref wins even though a different (also embedding-capable) model config
        // exists in the environment and would otherwise have been auto-defaulted.
        assertEquals(explicitId, captor.getValue().getEmbeddingModelConfigId());
    }

    @Test
    void proposeNewKnowledgeBase_anchorsCommitShaAndFlipsCleanOnDirectCommit() {
        when(knowledgeBaseRepository.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("kb-commit-sha-1", "kb-blob-sha-1"));

        GitChangeProposalService.NewKnowledgeBaseInput input =
                new GitChangeProposalService.NewKnowledgeBaseInput("Docs", null, null);

        service.proposeNewKnowledgeBase(ENV_ID, input, "user-1");

        // Same regression as proposeNewAgent_persistsModelConfigIdAndAnchorsCommitShaImmediately:
        // before the fix, a DirectCommit result (an unprotected environment's write, landing
        // immediately) left the row DIRTY forever with null sourceCommitSha/sourceBlobSha, hiding a
        // just-created KB from anything that filters on syncStatus == CLEAN (e.g. the test-query
        // endpoint).
        verify(knowledgeBaseRepository, times(2)).save(any(KnowledgeBaseEntity.class));
        org.mockito.ArgumentCaptor<KnowledgeBaseEntity> captor = org.mockito.ArgumentCaptor.forClass(KnowledgeBaseEntity.class);
        verify(knowledgeBaseRepository, times(2)).save(captor.capture());
        KnowledgeBaseEntity finalState = captor.getAllValues().get(captor.getAllValues().size() - 1);

        assertEquals("kb-commit-sha-1", finalState.getSourceCommitSha());
        assertEquals("kb-blob-sha-1", finalState.getSourceBlobSha());
        assertEquals(SyncStatus.CLEAN, finalState.getSyncStatus());
    }

    @Test
    void proposeNewKnowledgeBase_leavesDirtyOnPullRequestResult() {
        when(knowledgeBaseRepository.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.PullRequestResult(7, "https://example.invalid/pr/7", "kb-branch"));

        GitChangeProposalService.NewKnowledgeBaseInput input =
                new GitChangeProposalService.NewKnowledgeBaseInput("Docs", null, null);

        service.proposeNewKnowledgeBase(ENV_ID, input, "user-1");

        // A PullRequest's content isn't live on the branch yet -- the row must stay DIRTY, not be
        // anchored to a commit the served branch doesn't actually have.
        org.mockito.ArgumentCaptor<KnowledgeBaseEntity> captor = org.mockito.ArgumentCaptor.forClass(KnowledgeBaseEntity.class);
        verify(knowledgeBaseRepository, times(2)).save(captor.capture());
        assertEquals(SyncStatus.DIRTY, captor.getValue().getSyncStatus());
        assertEquals("https://example.invalid/pr/7", captor.getValue().getPendingPrUrl());
        assertNull(captor.getValue().getSourceCommitSha());
        assertNull(captor.getValue().getSourceBlobSha());
    }

    @Test
    void proposeNewKnowledgeBase_leavesNullWhenNoEmbeddingCapableModelConfigExists() {
        ModelConfigEntity anthropicOnly = ModelConfigEntity.builder()
                .id(UUID.randomUUID()).projectId(PROJECT_ID).provider(Provider.ANTHROPIC).modelName("claude-3")
                .maxRetries(3).retryInitialDelayMs(500).retryBackoffMultiplier(2.0).build();
        when(modelConfigRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(anthropicOnly));
        when(knowledgeBaseRepository.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c2", "b2"));

        GitChangeProposalService.NewKnowledgeBaseInput input =
                new GitChangeProposalService.NewKnowledgeBaseInput("Docs", null, null);

        service.proposeNewKnowledgeBase(ENV_ID, input, "user-1");

        // Two saves for a DirectCommit result -- see the comment on
        // proposeNewKnowledgeBase_defaultsEmbeddingModelWhenNotSpecified above.
        org.mockito.ArgumentCaptor<KnowledgeBaseEntity> captor = org.mockito.ArgumentCaptor.forClass(KnowledgeBaseEntity.class);
        verify(knowledgeBaseRepository, times(2)).save(captor.capture());
        assertNull(captor.getValue().getEmbeddingModelConfigId());
    }

    @Test
    void proposeKnowledgeBaseChange_anchorsCommitShaAndFlipsCleanOnDirectCommit() {
        UUID kbId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        KnowledgeBaseEntity existing = KnowledgeBaseEntity.builder()
                .id(kbId).environmentId(ENV_ID).slug("docs").filePath("knowledge/docs/kb.yaml")
                .embeddingModelConfigId(modelId).syncStatus(SyncStatus.DIRTY)
                .sourceCommitSha("old-commit").sourceBlobSha("old-blob").updatedAt(Instant.now())
                .build();
        when(knowledgeBaseRepository.findById(kbId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("kb-commit-sha-2", "kb-blob-sha-2"));

        GitChangeProposalService.KnowledgeBaseChangeInput input =
                new GitChangeProposalService.KnowledgeBaseChangeInput(modelId.toString(), null, com.platform.application.gitwrite.GitChangeProposalService.IntegrationChange.UNCHANGED);

        service.proposeKnowledgeBaseChange(ENV_ID, kbId, input, "base-sha", "user-1");

        // Same regression as proposeAgentChange_persistsUpdatedFieldsIncludingModelConfigId: before
        // the fix this callback (markDirtyIfWritten) only ever flipped syncStatus to DIRTY on a
        // successful DirectCommit and never anchored sourceCommitSha/sourceBlobSha to the real new
        // values, so the row stayed "pending" forever even though the write is live.
        org.mockito.ArgumentCaptor<KnowledgeBaseEntity> captor = org.mockito.ArgumentCaptor.forClass(KnowledgeBaseEntity.class);
        verify(knowledgeBaseRepository).save(captor.capture());
        assertEquals("kb-commit-sha-2", captor.getValue().getSourceCommitSha());
        assertEquals("kb-blob-sha-2", captor.getValue().getSourceBlobSha());
        assertEquals(SyncStatus.CLEAN, captor.getValue().getSyncStatus());
    }

    @Test
    void proposeKnowledgeBaseChange_forcesFullRebuildReindexWhenEmbeddingModelChanges() {
        UUID kbId = UUID.randomUUID();
        UUID oldModelId = UUID.randomUUID();
        UUID newModelId = UUID.randomUUID();
        KnowledgeBaseEntity existing = KnowledgeBaseEntity.builder()
                .id(kbId).environmentId(ENV_ID).slug("docs").filePath("knowledge/docs/kb.yaml")
                .embeddingModelConfigId(oldModelId).syncStatus(SyncStatus.CLEAN).updatedAt(Instant.now())
                .build();
        when(knowledgeBaseRepository.findById(kbId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c3", "b3"));

        GitChangeProposalService.KnowledgeBaseChangeInput input =
                new GitChangeProposalService.KnowledgeBaseChangeInput(newModelId.toString(), null, com.platform.application.gitwrite.GitChangeProposalService.IntegrationChange.UNCHANGED);

        service.proposeKnowledgeBaseChange(ENV_ID, kbId, input, "base-sha", "user-1");

        verify(knowledgeIngestionService).reindex(kbId, "user-1", true);
    }

    @Test
    void proposeKnowledgeBaseChange_incrementalReindexWhenOnlyChunkingConfigChanges() {
        UUID kbId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        KnowledgeBaseEntity existing = KnowledgeBaseEntity.builder()
                .id(kbId).environmentId(ENV_ID).slug("docs").filePath("knowledge/docs/kb.yaml")
                .embeddingModelConfigId(modelId).syncStatus(SyncStatus.CLEAN).updatedAt(Instant.now())
                .build();
        when(knowledgeBaseRepository.findById(kbId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c4", "b4"));

        GitChangeProposalService.KnowledgeBaseChangeInput input =
                new GitChangeProposalService.KnowledgeBaseChangeInput(modelId.toString(), Map.of("chunkSize", 500), com.platform.application.gitwrite.GitChangeProposalService.IntegrationChange.UNCHANGED);

        service.proposeKnowledgeBaseChange(ENV_ID, kbId, input, "base-sha", "user-1");

        verify(knowledgeIngestionService).reindex(kbId, "user-1", false);
    }

    @Test
    void proposeNewKnowledgeBase_rejectsSecondKnowledgeBaseInSameEnvironment() {
        KnowledgeBaseEntity existingKb = KnowledgeBaseEntity.builder()
                .id(UUID.randomUUID()).environmentId(ENV_ID).slug("existing-kb")
                .filePath("knowledge/existing-kb/kb.yaml").syncStatus(SyncStatus.CLEAN).updatedAt(Instant.now())
                .build();
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(existingKb));

        GitChangeProposalService.NewKnowledgeBaseInput input =
                new GitChangeProposalService.NewKnowledgeBaseInput("Second KB", null, null);

        IllegalArgumentException ex = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.proposeNewKnowledgeBase(ENV_ID, input, "user-1"));

        assertTrue(ex.getMessage().contains("existing-kb"), "error should name the existing KB: " + ex.getMessage());
        // Never reached git at all -- rejected before any write attempt.
        org.mockito.Mockito.verifyNoInteractions(gitWriteService);
    }

    @Test
    void proposeNewKnowledgeBase_withoutEmbeddingModel_defaultsToAnEmbeddingCapableModelConfig() {
        UUID modelConfigId = UUID.randomUUID();
        ModelConfigEntity embeddingCapable = ModelConfigEntity.builder()
                .id(modelConfigId).projectId(PROJECT_ID).provider(Provider.OPENAI).modelName("text-embedding-3-small")
                .maxRetries(3).retryInitialDelayMs(500).retryBackoffMultiplier(2.0).build();
        when(modelConfigRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(embeddingCapable));
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of());
        when(knowledgeBaseRepository.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("kb-auto-commit", "kb-auto-blob"));

        UUID result = service.proposeNewKnowledgeBase(
                ENV_ID, new GitChangeProposalService.NewKnowledgeBaseInput("Knowledge Base", null, null), "user-1").id();

        assertNotNull(result);
        org.mockito.ArgumentCaptor<KnowledgeBaseEntity> captor = org.mockito.ArgumentCaptor.forClass(KnowledgeBaseEntity.class);
        verify(knowledgeBaseRepository, times(2)).save(captor.capture());
        KnowledgeBaseEntity finalState = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertEquals(modelConfigId, finalState.getEmbeddingModelConfigId());
        assertEquals("kb-auto-commit", finalState.getSourceCommitSha());
        assertEquals(SyncStatus.CLEAN, finalState.getSyncStatus());
    }

    @Test
    void proposeKnowledgeBaseChange_noReindexWhenNothingRelevantChanges() {
        UUID kbId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        KnowledgeBaseEntity existing = KnowledgeBaseEntity.builder()
                .id(kbId).environmentId(ENV_ID).slug("docs").filePath("knowledge/docs/kb.yaml")
                .embeddingModelConfigId(modelId).syncStatus(SyncStatus.CLEAN).updatedAt(Instant.now())
                .build();
        when(knowledgeBaseRepository.findById(kbId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c5", "b5"));

        GitChangeProposalService.KnowledgeBaseChangeInput input =
                new GitChangeProposalService.KnowledgeBaseChangeInput(modelId.toString(), null, com.platform.application.gitwrite.GitChangeProposalService.IntegrationChange.UNCHANGED);

        service.proposeKnowledgeBaseChange(ENV_ID, kbId, input, "base-sha", "user-1");

        verify(knowledgeIngestionService, never()).reindex(any(), any(), anyBoolean());
    }

    @Test
    void pullRequest_knowledgeBaseChangeKeepsServedConfigAndDoesNotReindex() {
        f.protectEnvironment();
        UUID kbId = UUID.randomUUID();
        UUID servedModel = UUID.randomUUID();
        KnowledgeBaseEntity kb = KnowledgeBaseEntity.builder().id(kbId).environmentId(ENV_ID).slug("faq")
                .filePath("knowledge/faq/kb.yaml").embeddingModelConfigId(servedModel).sourceBlobSha("blob-k")
                .syncStatus(SyncStatus.CLEAN).updatedAt(Instant.now()).build();
        when(knowledgeBaseRepository.findById(kbId)).thenReturn(Optional.of(kb));
        when(kbSourceRepository.findByKnowledgeBaseId(kbId)).thenReturn(List.of());

        service.proposeKnowledgeBaseChange(ENV_ID, kbId, new GitChangeProposalService.KnowledgeBaseChangeInput(
                UUID.randomUUID().toString(), Map.of("chunkSize", 400), com.platform.application.gitwrite.GitChangeProposalService.IntegrationChange.UNCHANGED), "blob-k", "user-1");

        assertEquals(servedModel, kb.getEmbeddingModelConfigId());
        assertNull(kb.getChunkingConfig());
        assertEquals("https://git.example.test/pr/9", kb.getPendingPrUrl());
        verify(knowledgeIngestionService, never()).reindex(any(), any(), anyBoolean());
    }
}
