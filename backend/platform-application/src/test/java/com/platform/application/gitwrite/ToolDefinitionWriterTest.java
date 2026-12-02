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
 * Tools through the shared write path: a pull request never changes the served row.
 *
 * <p>Exercised as a plain unit ({@link GitWriteFixture}: every persistence/git-write collaborator
 * mocked via Mockito).
 */
class ToolDefinitionWriterTest {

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
    private ToolDefinitionWriter service;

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
        service = f.tools;
    }

    @Test
    void pullRequest_toolChangeAndDeleteKeepServedRow() {
        f.protectEnvironment();
        UUID toolId = UUID.randomUUID();
        com.platform.persistence.jpa.entity.ToolEntity tool = com.platform.persistence.jpa.entity.ToolEntity.builder()
                .id(toolId).environmentId(ENV_ID).slug("lookup").filePath("tools/lookup/tool.yaml")
                .kind(com.platform.domain.ToolKind.HTTP).description("Served").sourceBlobSha("blob-t")
                .syncStatus(SyncStatus.CLEAN).updatedAt(Instant.now()).build();
        ToolRepository tools = f.toolRepository;
        when(tools.findById(toolId)).thenReturn(Optional.of(tool));

        service.proposeToolChange(ENV_ID, toolId, new GitChangeProposalService.ToolChangeInput(
                "Proposed", com.platform.domain.ToolKind.HTTP, Map.of(), Map.of(), Map.of(), null), "blob-t", "user-1");
        assertEquals("Served", tool.getDescription());
        assertEquals("https://git.example.test/pr/9", tool.getPendingPrUrl());

        service.deleteTool(ENV_ID, toolId, "user-1");
        verify(tools, never()).deleteById(toolId);
        assertEquals(SyncStatus.DIRTY, tool.getSyncStatus());
    }
}
