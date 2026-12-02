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
 * The environment's main (Oracle) agent: returned, adopted, or provisioned through the agent create path.
 *
 * <p>Exercised as a plain unit ({@link GitWriteFixture}: every persistence/git-write collaborator
 * mocked via Mockito).
 */
class MainAgentProvisionerTest {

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
    private MainAgentProvisioner service;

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
        service = f.mainAgents;
    }

    @Test
    void getOrCreateMainAgent_returnsExistingMainAgentIdWithoutAnyWrite() {
        UUID existingMainAgentId = UUID.randomUUID();
        EnvironmentEntity environmentWithMainAgent = EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(com.platform.persistence.jpa.entity.WriteMode.DIRECT)
                .protectionLevel("NONE").mainAgentId(existingMainAgentId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environmentWithMainAgent));

        UUID result = service.getOrCreateMainAgent(ENV_ID, "user-1");

        assertEquals(existingMainAgentId, result);
        org.mockito.Mockito.verifyNoInteractions(gitWriteService);
        verify(agentRepository, never()).findByEnvironmentIdAndSlug(any(), any());
    }

    @Test
    void getOrCreateMainAgent_adoptsExistingOracleSlugAgentWhenPresent() {
        UUID existingOracleId = UUID.randomUUID();
        AgentEntity existingOracle = AgentEntity.builder()
                .id(existingOracleId).environmentId(ENV_ID).slug("oracle").filePath("agents/oracle/agent.yaml")
                .name("Oracle").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findByEnvironmentIdAndSlug(ENV_ID, "oracle")).thenReturn(Optional.of(existingOracle));

        UUID result = service.getOrCreateMainAgent(ENV_ID, "user-1");

        assertEquals(existingOracleId, result);
        // Adopted, not duplicated -- no git write for a brand-new agent.
        org.mockito.Mockito.verifyNoInteractions(gitWriteService);
        org.mockito.ArgumentCaptor<EnvironmentEntity> captor = org.mockito.ArgumentCaptor.forClass(EnvironmentEntity.class);
        verify(environmentRepository).save(captor.capture());
        assertEquals(existingOracleId, captor.getValue().getMainAgentId());
    }

    @Test
    void getOrCreateMainAgent_createsNewOracleAgentViaProposeNewAgentWhenNoneExists() {
        when(agentRepository.findByEnvironmentIdAndSlug(ENV_ID, "oracle")).thenReturn(Optional.empty());
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("oracle-commit", "oracle-blob"));

        UUID result = service.getOrCreateMainAgent(ENV_ID, "user-1");

        assertNotNull(result);
        org.mockito.ArgumentCaptor<AgentEntity> agentCaptor = org.mockito.ArgumentCaptor.forClass(AgentEntity.class);
        verify(agentRepository, times(2)).save(agentCaptor.capture());
        AgentEntity savedOracle = agentCaptor.getAllValues().get(agentCaptor.getAllValues().size() - 1);
        assertEquals("Oracle", savedOracle.getName());
        assertEquals(result, savedOracle.getId());

        org.mockito.ArgumentCaptor<EnvironmentEntity> envCaptor = org.mockito.ArgumentCaptor.forClass(EnvironmentEntity.class);
        verify(environmentRepository).save(envCaptor.capture());
        assertEquals(result, envCaptor.getValue().getMainAgentId());
    }

    @Test
    void getOrCreateMainAgent_throwsWhenGitWriteNeverLands() {
        when(agentRepository.findByEnvironmentIdAndSlug(ENV_ID, "oracle")).thenReturn(Optional.empty());
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.StaleBaseResult("current-sha", "your-sha"));

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> service.getOrCreateMainAgent(ENV_ID, "user-1"));
        // Never anchored -- no successful write to point the environment at.
        verify(environmentRepository, never()).save(any(EnvironmentEntity.class));
    }
}
