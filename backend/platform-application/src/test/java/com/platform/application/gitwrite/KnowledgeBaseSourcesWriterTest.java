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
 * An API source edit writes kb.yaml first; the rows change only on a direct commit.
 *
 * <p>Exercised as a plain unit ({@link GitWriteFixture}: every persistence/git-write collaborator
 * mocked via Mockito).
 */
class KnowledgeBaseSourcesWriterTest {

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
    private KnowledgeBaseSourcesWriter service;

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
        service = f.knowledgeBaseSources;
    }

    private static final List<com.platform.sync.ParsedKbSource> NEW_SOURCES =
            List.of(new com.platform.sync.ParsedKbSource("url", "https://docs.example.test/faq", null));

    /** Follow-up: an API source edit writes kb.yaml first; the rows change only on a direct commit. */
    @Test
    void proposeKnowledgeBaseSourcesChange_directCommit_writesKbYamlThenAppliesRows() {
        UUID kbId = UUID.randomUUID();
        KnowledgeBaseEntity kb = f.gitKb(kbId);
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c2", "kb-blob-2"));
        java.util.concurrent.atomic.AtomicInteger applied = new java.util.concurrent.atomic.AtomicInteger();

        ChangeProposalResult result = service.proposeKnowledgeBaseSourcesChange(kbId, NEW_SOURCES, "user-1", applied::incrementAndGet);

        assertEquals(new ChangeProposalResult.DirectCommit("c2", "kb-blob-2"), result);
        org.mockito.ArgumentCaptor<GitWriteService.ProposeChangeCommand> command =
                org.mockito.ArgumentCaptor.forClass(GitWriteService.ProposeChangeCommand.class);
        verify(gitWriteService).proposeChange(command.capture());
        assertEquals("kb-blob-1", command.getValue().baseBlobSha());
        org.mockito.ArgumentCaptor<com.platform.sync.ParsedEntity> parsed = org.mockito.ArgumentCaptor.forClass(com.platform.sync.ParsedEntity.class);
        verify(yamlEntitySerializer).toYaml(parsed.capture());
        assertEquals(NEW_SOURCES, ((com.platform.sync.ParsedKnowledgeBase) parsed.getValue()).sources());
        assertEquals(1, applied.get());
        assertEquals("kb-blob-2", kb.getSourceBlobSha());
        assertEquals(SyncStatus.CLEAN, kb.getSyncStatus());
    }

    @Test
    void proposeKnowledgeBaseSourcesChange_pullRequest_leavesRowsAloneAndMarksPending() {
        UUID kbId = UUID.randomUUID();
        KnowledgeBaseEntity kb = f.gitKb(kbId);
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.PullRequestResult(9, "https://git.example.test/pr/9", "platform/docs"));
        java.util.concurrent.atomic.AtomicInteger applied = new java.util.concurrent.atomic.AtomicInteger();

        ChangeProposalResult result = service.proposeKnowledgeBaseSourcesChange(kbId, NEW_SOURCES, "user-1", applied::incrementAndGet);

        assertTrue(result instanceof ChangeProposalResult.PullRequest);
        assertEquals(0, applied.get(), "a pull request never changes the served rows");
        assertEquals("https://git.example.test/pr/9", kb.getPendingPrUrl());
        assertEquals("kb-blob-1", kb.getSourceBlobSha());
    }

    @Test
    void proposeKnowledgeBaseSourcesChange_staleBase_changesNothing() {
        UUID kbId = UUID.randomUUID();
        f.gitKb(kbId);
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.StaleBaseResult("kb-blob-9", "kb-blob-1"));
        java.util.concurrent.atomic.AtomicInteger applied = new java.util.concurrent.atomic.AtomicInteger();

        ChangeProposalResult result = service.proposeKnowledgeBaseSourcesChange(kbId, NEW_SOURCES, "user-1", applied::incrementAndGet);

        assertTrue(result instanceof ChangeProposalResult.StaleBase);
        assertEquals(0, applied.get());
        verify(knowledgeBaseRepository, never()).save(any(KnowledgeBaseEntity.class));
    }
}
