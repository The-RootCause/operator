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
 * Agents through the shared write path: creates anchor their row, changes persist the served fields
 * synchronously (no webhook-driven resync is guaranteed to fire, e.g. a manually-provisioned Gitea
 * project), the main (Oracle) agent can be neither renamed nor deleted, and a pull request never
 * changes the served row.
 *
 * <p>Exercised as a plain unit ({@link GitWriteFixture}: every persistence/git-write collaborator
 * mocked via Mockito).
 */
class AgentDefinitionWriterTest {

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
    private AgentDefinitionWriter service;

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
        service = f.agents;
    }

    @Test
    void proposeNewAgent_persistsModelConfigIdAndAnchorsCommitShaImmediately() {
        UUID modelConfigId = UUID.randomUUID();
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("commit-sha-1", "blob-sha-1"));
        when(agentRepository.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());

        GitChangeProposalService.NewAgentInput input = new GitChangeProposalService.NewAgentInput(
                "Support Bot", "desc", "instructions", modelConfigId.toString(), List.of("tool-a"), List.of(), null, null, null);

        GitChangeProposalService.NewEntityResult result = service.proposeNewAgent(ENV_ID, input, "user-1");

        assertEquals(new ChangeProposalResult.DirectCommit("commit-sha-1", "blob-sha-1"), result.changeResult());

        verify(agentRepository, times(2)).save(any(AgentEntity.class));
        org.mockito.ArgumentCaptor<AgentEntity> captor = org.mockito.ArgumentCaptor.forClass(AgentEntity.class);
        verify(agentRepository, times(2)).save(captor.capture());
        AgentEntity finalState = captor.getAllValues().get(captor.getAllValues().size() - 1);

        // The actual regression: modelConfigId must be readable on the VERY NEXT GET, without
        // waiting on a webhook-driven git-sync resync that never fires for a manually-provisioned
        // project.
        assertEquals(modelConfigId, finalState.getModelConfigId());
        assertEquals("Support Bot", finalState.getName());
        // The DirectCommit anchor: without this, this agent's very next edit 409s as a false
        // STALE_BASE conflict because the row's own base sha never advances past null.
        assertEquals("commit-sha-1", finalState.getSourceCommitSha());
        assertEquals("blob-sha-1", finalState.getSourceBlobSha());
        assertEquals(SyncStatus.CLEAN, finalState.getSyncStatus());
    }

    /**
     * A gitless project's edit takes the same path as a git one: GitWriteService against the virtual
     * repository (provider GITLESS, repo gitless/&lt;projectId&gt;, branch = the environment's), never
     * as a pull request, and the row is anchored to the returned blob sha (the version token).
     */
    @Test
    void proposeAgentChange_gitless_writesTheVirtualRepositoryThroughGitWriteService() {
        f.stubGitlessEnvironmentAndProject();
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(GITLESS_ENV_ID).slug("helper").filePath("agents/helper/agent.yaml").name("Helper")
                .instructionsText("old").sourceBlobSha("blob-old").syncStatus(SyncStatus.CLEAN).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("head-2", "blob-new"));

        ChangeProposalResult result = service.proposeAgentChange(GITLESS_ENV_ID, agentId,
                new GitChangeProposalService.AgentChangeInput("Helper", null, "new", null, null, null, null, null, null), "blob-old", "user-1");

        assertEquals(new ChangeProposalResult.DirectCommit("head-2", "blob-new"), result);
        org.mockito.ArgumentCaptor<GitWriteService.ProposeChangeCommand> command =
                org.mockito.ArgumentCaptor.forClass(GitWriteService.ProposeChangeCommand.class);
        verify(gitWriteService).proposeChange(command.capture());
        assertEquals(GitProvider.GITLESS, command.getValue().target().provider());
        assertEquals("gitless", command.getValue().target().repoOwner());
        assertEquals(GITLESS_PROJECT_ID.toString(), command.getValue().target().repoName());
        assertEquals("main", command.getValue().target().branch());
        assertEquals("blob-old", command.getValue().baseBlobSha());
        assertEquals(false, command.getValue().protectedEnvironment());
        assertEquals("blob-new", existing.getSourceBlobSha());
        assertEquals("new", existing.getInstructionsText());
    }

    /** A stale gitless base is a 409 like git's, without a sync-conflict row (nothing to reconcile). */
    @Test
    void proposeAgentChange_gitless_staleBaseIsNotRecordedAsASyncConflict() {
        f.stubGitlessEnvironmentAndProject();
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(GITLESS_ENV_ID).slug("helper").filePath("agents/helper/agent.yaml").name("Helper")
                .instructionsText("old").sourceBlobSha("blob-a").syncStatus(SyncStatus.CLEAN).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.StaleBaseResult("blob-b", "blob-a"));

        ChangeProposalResult result = service.proposeAgentChange(GITLESS_ENV_ID, agentId,
                new GitChangeProposalService.AgentChangeInput("Helper", null, "new", null, null, null, null, null, null), "blob-a", "user-1");

        assertEquals(new ChangeProposalResult.StaleBase("blob-b", "blob-a"), result);
        assertEquals("old", existing.getInstructionsText());
        verify(conflictNotificationPort, never()).notifyConflict(any());
    }

    /** An embedding-only model config is rejected as an agent's chat model, before any write. */
    @Test
    void proposeAgentChange_rejectsEmbeddingOnlyModelConfig() {
        f.stubGitlessEnvironmentAndProject();
        UUID agentId = UUID.randomUUID();
        UUID embeddingId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(GITLESS_ENV_ID).slug("support-bot").filePath("agents/support-bot/agent.yaml")
                .name("Support Bot").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(modelConfigRepository.findById(embeddingId)).thenReturn(Optional.of(ModelConfigEntity.builder()
                .id(embeddingId).provider(Provider.OPENAI).modelName("text-embedding-3-small").kind("EMBEDDING").build()));

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.proposeAgentChange(GITLESS_ENV_ID, agentId,
                        new GitChangeProposalService.AgentChangeInput("Support Bot", null, null, embeddingId.toString(),
                                List.of(), List.of(), null, null, null), null, "user-1"));
        verify(agentRepository, never()).save(any(AgentEntity.class));
    }

    /** An omitted name is a 400 (IllegalArgumentException), not a NOT NULL-driven 409. */
    @Test
    void proposeAgentChange_missingNameIsRejectedBeforeAnyWrite() {
        f.stubGitlessEnvironmentAndProject();
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(GITLESS_ENV_ID).slug("support-bot").filePath("agents/support-bot/agent.yaml")
                .name("Support Bot").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));

        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.proposeAgentChange(GITLESS_ENV_ID, agentId,
                        new GitChangeProposalService.AgentChangeInput(null, "x", null, null, null, null, null, null, null), null, "user-1"));
        assertEquals("name is required", e.getMessage());
        verify(agentRepository, never()).save(any(AgentEntity.class));
        verify(gitWriteService, never()).proposeChange(any());
    }

    /** Routing fields survive a save that doesn't mention them (git mode): row and agent.yaml keep them. */
    @Test
    @SuppressWarnings("unchecked")
    void proposeAgentChange_keepsRuntimeAndSharedPromptsWhenOmittedAndWritesThemToYaml() throws Exception {
        UUID agentId = UUID.randomUUID();
        ObjectMapper json = new ObjectMapper();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(ENV_ID).slug("support-bot").filePath("agents/support-bot/agent.yaml")
                .name("Bot").instructionsText("Old").sharedInstructionsText("Be brief.").guardrailsText("No secrets.")
                .runtimeOptions(json.readTree("{\"inheritGuardrails\":false}"))
                .syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("commit-sha-2", "blob-sha-2"));

        service.proposeAgentChange(ENV_ID, agentId, new GitChangeProposalService.AgentChangeInput(
                "Bot", null, "New", null, List.of(), List.of(), null, null, null), "blob-sha-old", "user-1");

        org.mockito.ArgumentCaptor<com.platform.sync.ParsedEntity> yaml = org.mockito.ArgumentCaptor.forClass(com.platform.sync.ParsedEntity.class);
        verify(yamlEntitySerializer).toYaml(yaml.capture());
        com.platform.sync.ParsedAgent written = (com.platform.sync.ParsedAgent) yaml.getValue();
        assertEquals("Be brief.", written.sharedInstructionsText());
        assertEquals("No secrets.", written.guardrailsText());
        assertEquals(java.util.Map.of("inheritGuardrails", false), written.runtime());
        assertEquals("Be brief.", existing.getSharedInstructionsText());
        assertEquals(json.readTree("{\"inheritGuardrails\":false}"), existing.getRuntimeOptions());

        // {} clears the runtime block; "" clears a shared text; neither key is then written.
        service.proposeAgentChange(ENV_ID, agentId, new GitChangeProposalService.AgentChangeInput(
                "Bot", null, "New", null, List.of(), List.of(), "", null, json.createObjectNode()), "blob-sha-2", "user-1");
        verify(yamlEntitySerializer, org.mockito.Mockito.times(2)).toYaml(yaml.capture());
        assertNull(((com.platform.sync.ParsedAgent) yaml.getValue()).runtime());
        assertNull(((com.platform.sync.ParsedAgent) yaml.getValue()).sharedInstructionsText());
        assertNull(existing.getRuntimeOptions());
        assertNull(existing.getSharedInstructionsText());
        assertEquals("No secrets.", existing.getGuardrailsText());
    }

    @Test
    void proposeAgentChange_invalidRuntimeIsA400OnTheField() throws Exception {
        f.stubGitlessEnvironmentAndProject();
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(GITLESS_ENV_ID).slug("support-bot").filePath("agents/support-bot/agent.yaml")
                .name("Bot").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        com.fasterxml.jackson.databind.JsonNode bad = new ObjectMapper().readTree("{\"directTool\": {\"tool\": \"x\"}}");
        com.platform.application.validation.InvalidFieldException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.platform.application.validation.InvalidFieldException.class,
                () -> service.proposeAgentChange(GITLESS_ENV_ID, agentId, new GitChangeProposalService.AgentChangeInput(
                        "Bot", null, null, null, List.of(), List.of(), null, null, bad), null, "user-1"));
        assertEquals("runtime.directTool.message", e.field());
        verify(gitWriteService, org.mockito.Mockito.never()).proposeChange(any());
    }

    @Test
    void proposeAgentChange_persistsUpdatedFieldsIncludingModelConfigId() {
        UUID agentId = UUID.randomUUID();
        UUID oldModelConfigId = UUID.randomUUID();
        UUID newModelConfigId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId)
                .environmentId(ENV_ID)
                .slug("support-bot")
                .filePath("agents/support-bot/agent.yaml")
                .name("Old Name")
                .description("Old description")
                .instructionsText("Old instructions")
                .modelConfigId(oldModelConfigId)
                .syncStatus(SyncStatus.CLEAN)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("commit-sha-2", "blob-sha-2"));

        GitChangeProposalService.AgentChangeInput input = new GitChangeProposalService.AgentChangeInput(
                "New Name", "New description", "New instructions", newModelConfigId.toString(),
                List.of("tool-a", "tool-b"), List.of(), null, null, null);

        ChangeProposalResult result = service.proposeAgentChange(ENV_ID, agentId, input, "blob-sha-old", "user-1");

        assertEquals(new ChangeProposalResult.DirectCommit("commit-sha-2", "blob-sha-2"), result);

        org.mockito.ArgumentCaptor<AgentEntity> captor = org.mockito.ArgumentCaptor.forClass(AgentEntity.class);
        verify(agentRepository).save(captor.capture());
        AgentEntity saved = captor.getValue();

        // Before the fix, none of these four fields were ever written back onto the row — only
        // syncStatus flipped to DIRTY — so a saved agent showed its OLD definition on the very
        // next load.
        assertEquals("New Name", saved.getName());
        assertEquals("New description", saved.getDescription());
        assertEquals("New instructions", saved.getInstructionsText());
        assertEquals(newModelConfigId, saved.getModelConfigId());
        assertEquals("commit-sha-2", saved.getSourceCommitSha());
        assertEquals("blob-sha-2", saved.getSourceBlobSha());
        assertEquals(SyncStatus.CLEAN, saved.getSyncStatus());
    }

    @Test
    void proposeAgentChange_blankModelConfigRefClearsModelConfigId() {
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId)
                .environmentId(ENV_ID)
                .slug("support-bot")
                .filePath("agents/support-bot/agent.yaml")
                .name("Name")
                .modelConfigId(UUID.randomUUID())
                .syncStatus(SyncStatus.CLEAN)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("commit-sha-3", "blob-sha-3"));

        GitChangeProposalService.AgentChangeInput input = new GitChangeProposalService.AgentChangeInput(
                "Name", "desc", "instructions", "", List.of(), List.of(), null, null, null);

        service.proposeAgentChange(ENV_ID, agentId, input, "blob-sha-old", "user-1");

        org.mockito.ArgumentCaptor<AgentEntity> captor = org.mockito.ArgumentCaptor.forClass(AgentEntity.class);
        verify(agentRepository).save(captor.capture());
        assertNotNull(captor.getValue());
        assertEquals(null, captor.getValue().getModelConfigId());
    }

    @Test
    void proposeAgentChange_invalidModelConfigRefThrows() {
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId)
                .environmentId(ENV_ID)
                .slug("support-bot")
                .filePath("agents/support-bot/agent.yaml")
                .name("Name")
                .syncStatus(SyncStatus.CLEAN)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("commit-sha-4", "blob-sha-4"));

        GitChangeProposalService.AgentChangeInput input = new GitChangeProposalService.AgentChangeInput(
                "Name", "desc", "instructions", "not-a-uuid", List.of(), List.of(), null, null, null);

        org.junit.jupiter.api.function.Executable call =
                () -> service.proposeAgentChange(ENV_ID, agentId, input, "blob-sha-old", "user-1");

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, call);
    }

    @Test
    void deleteAgent_directCommitDeletesRowAndCarriesConversationCountInAudit() {
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId)
                .environmentId(ENV_ID)
                .slug("support-bot")
                .filePath("agents/support-bot/agent.yaml")
                .name("Support Bot")
                .sourceBlobSha("blob-sha-old")
                .syncStatus(SyncStatus.CLEAN)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(conversationRepository.countByAgentId(agentId)).thenReturn(3L);
        when(gitWriteService.deleteFile(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("commit-sha-del", null));

        ChangeProposalResult result = service.deleteAgent(ENV_ID, agentId, "user-1");

        assertEquals(new ChangeProposalResult.DirectCommit("commit-sha-del", null), result);
        verify(agentRepository).deleteById(agentId);
    }

    @Test
    void deleteAgent_rejectsEnvironmentsMainOracleAgent() {
        UUID oracleId = UUID.randomUUID();
        AgentEntity oracle = AgentEntity.builder()
                .id(oracleId)
                .environmentId(ENV_ID)
                .slug("oracle")
                .filePath("agents/oracle/agent.yaml")
                .name("Oracle")
                .syncStatus(SyncStatus.CLEAN)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(agentRepository.findById(oracleId)).thenReturn(Optional.of(oracle));
        EnvironmentEntity environmentWithOracle = EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false)
                .writeMode(com.platform.persistence.jpa.entity.WriteMode.DIRECT)
                .protectionLevel("NONE").mainAgentId(oracleId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environmentWithOracle));

        org.junit.jupiter.api.function.Executable call = () -> service.deleteAgent(ENV_ID, oracleId, "user-1");

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, call);
        // The Oracle guard must be checked BEFORE any git write is attempted.
        verify(gitWriteService, never()).deleteFile(any());
        verify(agentRepository, never()).deleteById(any());
    }

    @Test
    void deleteAgent_agentNotFoundThrows() {
        UUID missingAgentId = UUID.randomUUID();
        when(agentRepository.findById(missingAgentId)).thenReturn(Optional.empty());

        org.junit.jupiter.api.function.Executable call = () -> service.deleteAgent(ENV_ID, missingAgentId, "user-1");

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, call);
        verify(gitWriteService, never()).deleteFile(any());
    }

    @Test
    void deleteAgent_staleBaseLeavesRowAndFileUntouched() {
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId)
                .environmentId(ENV_ID)
                .slug("support-bot")
                .filePath("agents/support-bot/agent.yaml")
                .name("Support Bot")
                .sourceBlobSha("blob-sha-old")
                .syncStatus(SyncStatus.CLEAN)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        when(conversationRepository.countByAgentId(agentId)).thenReturn(0L);
        when(gitWriteService.deleteFile(any()))
                .thenReturn(new GitWriteService.StaleBaseResult("current-blob-sha", "blob-sha-old"));

        ChangeProposalResult result = service.deleteAgent(ENV_ID, agentId, "user-1");

        assertEquals(new ChangeProposalResult.StaleBase("current-blob-sha", "blob-sha-old"), result);
        verify(agentRepository, never()).deleteById(any());
    }

    @Test
    void proposeAgentChange_rejectsRenamingTheMainAgent() {
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(ENV_ID).slug("oracle").filePath("agents/oracle/agent.yaml")
                .name("Oracle").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        EnvironmentEntity environmentWithMainAgent = EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(com.platform.persistence.jpa.entity.WriteMode.DIRECT)
                .protectionLevel("NONE").mainAgentId(agentId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environmentWithMainAgent));

        GitChangeProposalService.AgentChangeInput input = new GitChangeProposalService.AgentChangeInput(
                "Renamed Oracle", "desc", "instructions", null, List.of(), List.of(), null, null, null);

        IllegalArgumentException ex = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.proposeAgentChange(ENV_ID, agentId, input, "blob-sha", "user-1"));

        assertTrue(ex.getMessage().toLowerCase().contains("rename"), "error should mention renaming: " + ex.getMessage());
        org.mockito.Mockito.verifyNoInteractions(gitWriteService);
    }

    @Test
    void proposeAgentChange_allowsNonNameChangesToTheMainAgent() {
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(ENV_ID).slug("oracle").filePath("agents/oracle/agent.yaml")
                .name("Oracle").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        EnvironmentEntity environmentWithMainAgent = EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(com.platform.persistence.jpa.entity.WriteMode.DIRECT)
                .protectionLevel("NONE").mainAgentId(agentId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environmentWithMainAgent));
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("c-oracle", "b-oracle"));

        // Same name ("Oracle"), different description/instructions -- must stay allowed.
        GitChangeProposalService.AgentChangeInput input = new GitChangeProposalService.AgentChangeInput(
                "Oracle", "new description", "new instructions", null, List.of(), List.of(), null, null, null);

        ChangeProposalResult result = service.proposeAgentChange(ENV_ID, agentId, input, "blob-sha", "user-1");

        assertEquals(new ChangeProposalResult.DirectCommit("c-oracle", "b-oracle"), result);
    }

    @Test
    void proposeAgentChange_allowsRenamingANonMainAgent() {
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(ENV_ID).slug("support-bot").filePath("agents/support-bot/agent.yaml")
                .name("Support Bot").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        // Environment's main agent is a DIFFERENT agent -- renaming this one must stay allowed.
        EnvironmentEntity environmentWithDifferentMainAgent = EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(com.platform.persistence.jpa.entity.WriteMode.DIRECT)
                .protectionLevel("NONE").mainAgentId(UUID.randomUUID()).createdAt(Instant.now()).build();
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environmentWithDifferentMainAgent));
        when(gitWriteService.proposeChange(any()))
                .thenReturn(new GitWriteService.DirectCommitResult("c-rename", "b-rename"));

        GitChangeProposalService.AgentChangeInput input = new GitChangeProposalService.AgentChangeInput(
                "Renamed Bot", "desc", "instructions", null, List.of(), List.of(), null, null, null);

        ChangeProposalResult result = service.proposeAgentChange(ENV_ID, agentId, input, "blob-sha", "user-1");

        assertEquals(new ChangeProposalResult.DirectCommit("c-rename", "b-rename"), result);
    }

    /** Audit #1: an ordinary agent edit serializes the stored relations — never empty lists. */
    @Test
    void proposeAgentChange_serializesStoredRelationsIntoAgentYaml() {
        AgentEntity agent = f.gitAgent();
        com.platform.application.agent.AgentRelationsService relations = f.relationsMock(agent, GitWriteFixture.storedRelations());
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c2", "b2"));

        service.proposeAgentChange(ENV_ID, agent.getId(), new GitChangeProposalService.AgentChangeInput(
                "Desk", null, "Help more.", null, null, null, null, null, null), "blob-1", "user-1");

        org.mockito.ArgumentCaptor<com.platform.sync.ParsedEntity> yaml = org.mockito.ArgumentCaptor.forClass(com.platform.sync.ParsedEntity.class);
        verify(yamlEntitySerializer).toYaml(yaml.capture());
        com.platform.sync.ParsedAgent written = (com.platform.sync.ParsedAgent) yaml.getValue();
        assertEquals(GitWriteFixture.storedRelations().tools(), written.tools());
        assertEquals(GitWriteFixture.storedRelations().knowledgeBases(), written.knowledgeBases());
        assertEquals(GitWriteFixture.storedRelations().subagents(), written.subagents());
        assertEquals(Boolean.TRUE, written.allowHumanHandoff());
        // Refs not sent → relations unchanged, nothing re-applied.
        verify(relations, never()).apply(any(AgentEntity.class), any(com.platform.application.agent.AgentRelations.class));
    }

    @Test
    void proposeAgentChange_unknownLibrarySkillIsA400OnItsIndex() throws Exception {
        f.stubGitlessEnvironmentAndProject();
        UUID agentId = UUID.randomUUID();
        AgentEntity existing = AgentEntity.builder()
                .id(agentId).environmentId(GITLESS_ENV_ID).slug("support-bot").filePath("agents/support-bot/agent.yaml")
                .name("Bot").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(existing));
        com.platform.persistence.jpa.repository.SkillRepository skills = mock(com.platform.persistence.jpa.repository.SkillRepository.class);
        when(skills.findByEnvironmentIdAndSlug(GITLESS_ENV_ID, "refund-policy"))
                .thenReturn(Optional.of(com.platform.persistence.jpa.entity.SkillEntity.builder().slug("refund-policy").build()));
        when(skills.findByEnvironmentIdAndSlug(GITLESS_ENV_ID, "gone")).thenReturn(Optional.empty());
        f.skillRepository.set(skills);
        com.fasterxml.jackson.databind.JsonNode runtime = new ObjectMapper().readTree(
                "{\"skills\": [\"refund-policy\", {\"name\": \"tone\", \"description\": \"d\", \"content\": \"c\"}, \"gone\"]}");

        com.platform.application.validation.InvalidFieldException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.platform.application.validation.InvalidFieldException.class,
                () -> service.proposeAgentChange(GITLESS_ENV_ID, agentId, new GitChangeProposalService.AgentChangeInput(
                        "Bot", null, null, null, List.of(), List.of(), null, null, runtime), null, "user-1"));
        assertEquals("runtime.skills[2]", e.field());
        verify(gitWriteService, never()).proposeChange(any());
    }

    @Test
    void requireKnownSkills_objectFormPointsAtItems_andNoRuntimeIsNotChecked() throws Exception {
        com.platform.persistence.jpa.repository.SkillRepository skills = mock(com.platform.persistence.jpa.repository.SkillRepository.class);
        when(skills.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        f.skillRepository.set(skills);
        com.platform.application.validation.InvalidFieldException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.platform.application.validation.InvalidFieldException.class,
                () -> service.requireKnownSkills(GITLESS_ENV_ID, new ObjectMapper().readTree(
                        "{\"skills\": {\"items\": [\"gone\"], \"scopeTools\": true}}")));
        assertEquals("runtime.skills.items[0]", e.field());
        service.requireKnownSkills(GITLESS_ENV_ID, null); // runtime not sent: an older agent stays saveable
    }

    /** Audit #3: agent.yaml names the model by slug; an API ref may be a slug or an id. */
    @Test
    void agentYamlWritesTheModelSlugAndAcceptsASlugRef() {
        AgentEntity agent = f.gitAgent();
        UUID modelId = UUID.randomUUID();
        com.platform.application.modelconfig.ModelConfigRefs refs = mock(com.platform.application.modelconfig.ModelConfigRefs.class);
        when(refs.refFor(modelId)).thenReturn("chat-default");
        when(refs.resolveId(PROJECT_ID, "chat-default")).thenReturn(Optional.of(modelId));
        f.modelConfigRefs.set(refs);
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c2", "b2"));

        service.proposeAgentChange(ENV_ID, agent.getId(), new GitChangeProposalService.AgentChangeInput(
                "Desk", null, "Help.", "chat-default", null, null, null, null, null), "blob-1", "user-1");

        org.mockito.ArgumentCaptor<com.platform.sync.ParsedEntity> yaml = org.mockito.ArgumentCaptor.forClass(com.platform.sync.ParsedEntity.class);
        verify(yamlEntitySerializer).toYaml(yaml.capture());
        assertEquals("chat-default", ((com.platform.sync.ParsedAgent) yaml.getValue()).modelConfigRef());
        assertEquals(modelId, agent.getModelConfigId());
    }

    @Test
    void pullRequest_agentChangeKeepsServedFields() {
        f.protectEnvironment();
        AgentEntity agent = f.gitAgent();
        UUID servedModel = UUID.randomUUID();
        agent.setModelConfigId(servedModel);
        com.platform.application.agent.AgentRelationsService relations = f.relationsMock(agent, GitWriteFixture.storedRelations());
        when(relations.withRefs(any(), any(), any(), any())).thenReturn(GitWriteFixture.storedRelations().withTools(Map.of()));

        ChangeProposalResult result = service.proposeAgentChange(ENV_ID, agent.getId(), new GitChangeProposalService.AgentChangeInput(
                "Desk", "New description", "New instructions", null, List.of(), null, "Shared", null, null), "blob-1", "user-1");

        assertTrue(result instanceof ChangeProposalResult.PullRequest);
        assertEquals("Help.", agent.getInstructionsText());
        assertNull(agent.getDescription());
        assertNull(agent.getSharedInstructionsText());
        assertEquals(servedModel, agent.getModelConfigId());
        assertEquals("blob-1", agent.getSourceBlobSha());
        assertEquals(SyncStatus.DIRTY, agent.getSyncStatus());
        assertEquals("https://git.example.test/pr/9", agent.getPendingPrUrl());
        // toolRefs: [] was sent, but the served grants stay until the merge.
        verify(relations, never()).apply(any(AgentEntity.class), any(com.platform.application.agent.AgentRelations.class));
    }
}
