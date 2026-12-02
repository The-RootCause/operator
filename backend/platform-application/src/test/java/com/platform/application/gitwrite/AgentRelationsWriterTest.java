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
 * Relation edits through agent.yaml: rows change only on a direct commit.
 *
 * <p>Exercised as a plain unit ({@link GitWriteFixture}: every persistence/git-write collaborator
 * mocked via Mockito).
 */
class AgentRelationsWriterTest {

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
    private AgentRelationsWriter service;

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
        service = f.agentRelations;
    }

    @Test
    void proposeAgentRelationsChange_directCommit_writesYamlThenAppliesRowsAndAnchors() {
        AgentEntity agent = f.gitAgent();
        com.platform.application.agent.AgentRelationsService relations = f.relationsMock(agent, GitWriteFixture.storedRelations());
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c2", "b2"));
        var desired = GitWriteFixture.storedRelations().withTools(Map.of());

        ChangeProposalResult result = service.proposeAgentRelationsChange(ENV_ID, agent.getId(), desired, "user-1");

        assertEquals(new ChangeProposalResult.DirectCommit("c2", "b2"), result);
        org.mockito.ArgumentCaptor<GitWriteService.ProposeChangeCommand> command =
                org.mockito.ArgumentCaptor.forClass(GitWriteService.ProposeChangeCommand.class);
        verify(gitWriteService).proposeChange(command.capture());
        assertEquals("blob-1", command.getValue().baseBlobSha(), "compare-and-swap against the agent's current file");
        verify(relations).apply(agent, desired);
        assertEquals("b2", agent.getSourceBlobSha());
        assertEquals(SyncStatus.CLEAN, agent.getSyncStatus());
    }

    /** Audit #5 for relations: a pending pull request never changes the served rows. */
    @Test
    void proposeAgentRelationsChange_pullRequest_leavesServedRowsAlone() {
        AgentEntity agent = f.gitAgent();
        com.platform.application.agent.AgentRelationsService relations = f.relationsMock(agent, GitWriteFixture.storedRelations());
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.PullRequestResult(7, "https://git.example.test/pr/7", "platform/desk"));

        ChangeProposalResult result = service.proposeAgentRelationsChange(ENV_ID, agent.getId(),
                GitWriteFixture.storedRelations().withTools(Map.of()), "user-1");

        assertTrue(result instanceof ChangeProposalResult.PullRequest);
        verify(relations, never()).apply(any(AgentEntity.class), any(com.platform.application.agent.AgentRelations.class));
        assertEquals("blob-1", agent.getSourceBlobSha());
        assertEquals(SyncStatus.DIRTY, agent.getSyncStatus());
    }

    @Test
    void proposeAgentRelationsChange_staleBase_changesNothing() {
        AgentEntity agent = f.gitAgent();
        com.platform.application.agent.AgentRelationsService relations = f.relationsMock(agent, GitWriteFixture.storedRelations());
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.StaleBaseResult("blob-9", "blob-1"));

        ChangeProposalResult result = service.proposeAgentRelationsChange(ENV_ID, agent.getId(),
                GitWriteFixture.storedRelations().withTools(Map.of()), "user-1");

        assertTrue(result instanceof ChangeProposalResult.StaleBase);
        verify(relations, never()).apply(any(AgentEntity.class), any(com.platform.application.agent.AgentRelations.class));
        verify(agentRepository, never()).save(any(AgentEntity.class));
    }
}
