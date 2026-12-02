package com.platform.application.compat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.chat.ChatEvent;
import com.platform.application.chat.ChatExecutionService;
import com.platform.application.chat.ConversationStateService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.traffic.TrafficSplitResolver;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Table-style coverage of {@code VoiceflowCompatService.resolveAgentId}'s rewritten resolution
 * order (explicit agentId / environment's main agent / lazy-provisioned main agent) — exercised
 * through the public {@link VoiceflowCompatService#interact} entry point with {@code request.type
 * = "launch"} (produces no traces of its own, so it doesn't require stubbing
 * {@code ChatExecutionService#streamTurn}). No test-container/embedded-Postgres infra exists in
 * this module — every collaborator is mocked via Mockito, matching
 * {@code GitChangeProposalServiceTest}'s established convention.
 */
class VoiceflowCompatServiceTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID ENV_ID = UUID.randomUUID();
    private static final String USER_ID = "external-user-1";

    private EnvironmentRepository environmentRepository;
    private AgentRepository agentRepository;
    private ConversationRepository conversationRepository;
    private ChatExecutionService chatExecutionService;
    private TrafficSplitResolver trafficSplitResolver;
    private GitChangeProposalService gitChangeProposalService;
    private ConversationStateService conversationStateService;
    private VoiceflowCompatService service;
    private final com.platform.application.TestProviders.Settable<com.platform.application.function.FunctionHookService> functionHooks =
            com.platform.application.TestProviders.settable();

    @BeforeEach
    void setUp() {
        environmentRepository = mock(EnvironmentRepository.class);
        agentRepository = mock(AgentRepository.class);
        conversationRepository = mock(ConversationRepository.class);
        chatExecutionService = mock(ChatExecutionService.class);
        trafficSplitResolver = mock(TrafficSplitResolver.class);
        gitChangeProposalService = mock(GitChangeProposalService.class);
        conversationStateService = mock(ConversationStateService.class);

        service = new VoiceflowCompatService(
                environmentRepository, agentRepository, conversationRepository,
                chatExecutionService, trafficSplitResolver, gitChangeProposalService, conversationStateService,
                mock(com.platform.application.state.StateShapeObservationService.class), functionHooks);

        // No traffic split configured for any of these tests -- routed environment == source environment.
        when(trafficSplitResolver.resolveEnvironment(any(), any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private static EnvironmentEntity environment(UUID mainAgentId) {
        return EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .mainAgentId(mainAgentId).createdAt(Instant.now()).build();
    }

    private static AgentEntity agent(UUID id, UUID environmentId) {
        return AgentEntity.builder()
                .id(id).environmentId(environmentId).slug("agent").filePath("agents/agent/agent.yaml")
                .name("Agent").syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    private com.platform.application.function.FunctionHookService hooksWithGreeting(UUID conversationId) {
        com.platform.application.function.FunctionHookService hooks =
                mock(com.platform.application.function.FunctionHookService.class);
        when(hooks.openingMessages(conversationId)).thenReturn(List.of(
                new com.platform.application.function.FunctionHookService.OpeningMessage(UUID.randomUUID(),
                        "Hello! How can I help?", "greeting", Instant.now())));
        functionHooks.set(hooks);

        return hooks;
    }

    @Test
    void launchThatCreatesTheConversationReturnsTheConversationStartedMessages() {
        UUID mainAgentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(mainAgentId)));
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment(mainAgentId)));
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(mainAgentId, USER_ID))
                .thenReturn(Optional.empty());
        UUID conversationId = UUID.randomUUID();
        when(chatExecutionService.startConversation(mainAgentId, USER_ID, Map.of())).thenReturn(conversationId);
        hooksWithGreeting(conversationId);

        List<VoiceflowTrace> traces = service.interact(PROJECT_ID, "main", null, USER_ID, "launch", null);

        org.assertj.core.api.Assertions.assertThat(traces).extracting(VoiceflowTrace::type).containsExactly("text");
        org.assertj.core.api.Assertions.assertThat(traces.get(0).payload()).containsEntry("message", "Hello! How can I help?");
    }

    @Test
    void launchOnAnExistingConversationReturnsNoOpeningMessagesAgain() {
        UUID mainAgentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(mainAgentId)));
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment(mainAgentId)));
        UUID conversationId = UUID.randomUUID();
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(mainAgentId, USER_ID))
                .thenReturn(Optional.of(com.platform.persistence.jpa.entity.ConversationEntity.builder()
                        .id(conversationId).agentId(mainAgentId).environmentId(ENV_ID).principalId(USER_ID)
                        .status("ACTIVE").createdAt(Instant.now()).build()));
        com.platform.application.function.FunctionHookService hooks = hooksWithGreeting(conversationId);

        org.assertj.core.api.Assertions.assertThat(service.interact(PROJECT_ID, "main", null, USER_ID, "launch", null)).isEmpty();
        verify(hooks, never()).openingMessages(any());
    }

    @Test
    void textThatCreatesTheConversationPrependsTheOpeningMessages() {
        UUID mainAgentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(mainAgentId)));
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment(mainAgentId)));
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(mainAgentId, USER_ID))
                .thenReturn(Optional.empty());
        UUID conversationId = UUID.randomUUID();
        when(chatExecutionService.startConversation(mainAgentId, USER_ID, Map.of())).thenReturn(conversationId);
        when(chatExecutionService.streamTurn(conversationId, "hi"))
                .thenReturn(reactor.core.publisher.Flux.just(new com.platform.application.chat.ChatEvent.DoneEvent("Hi there.")));
        hooksWithGreeting(conversationId);

        List<VoiceflowTrace> traces = service.interact(PROJECT_ID, "main", null, USER_ID, "text", "hi");

        org.assertj.core.api.Assertions.assertThat(traces).extracting(t -> t.payload().get("message"))
                .startsWith("Hello! How can I help?", "Hi there.");
    }

    @Test
    void explicitAgentIdWinsOutrightWhenItBelongsToTheResolvedEnvironment() {
        UUID explicitAgentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(UUID.randomUUID())));
        when(agentRepository.findById(explicitAgentId)).thenReturn(Optional.of(agent(explicitAgentId, ENV_ID)));
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(explicitAgentId, USER_ID))
                .thenReturn(Optional.empty());
        UUID conversationId = UUID.randomUUID();
        when(chatExecutionService.startConversation(explicitAgentId, USER_ID, Map.of())).thenReturn(conversationId);

        service.interact(PROJECT_ID, "main", explicitAgentId, USER_ID, "launch", null);

        verify(chatExecutionService).startConversation(explicitAgentId, USER_ID, Map.of());
        verify(gitChangeProposalService, never()).getOrCreateMainAgent(any(), any());
    }

    @Test
    void explicitAgentIdFromADifferentEnvironmentThrows() {
        UUID explicitAgentId = UUID.randomUUID();
        UUID otherEnvironmentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(UUID.randomUUID())));
        when(agentRepository.findById(explicitAgentId)).thenReturn(Optional.of(agent(explicitAgentId, otherEnvironmentId)));

        assertThrows(IllegalArgumentException.class,
                () -> service.interact(PROJECT_ID, "main", explicitAgentId, USER_ID, "launch", null));
    }

    @Test
    void noExplicitAgentIdUsesTheEnvironmentsMainAgentWhenAlreadySet() {
        UUID mainAgentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(mainAgentId)));
        // resolveAgentId re-fetches the (routed) environment by id to read mainAgentId.
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment(mainAgentId)));
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(mainAgentId, USER_ID))
                .thenReturn(Optional.empty());
        when(chatExecutionService.startConversation(mainAgentId, USER_ID, Map.of())).thenReturn(UUID.randomUUID());

        service.interact(PROJECT_ID, "main", null, USER_ID, "launch", null);

        verify(chatExecutionService).startConversation(mainAgentId, USER_ID, Map.of());
        verify(gitChangeProposalService, never()).getOrCreateMainAgent(any(), any());
    }

    @Test
    void noExplicitAgentIdAndNoMainAgentYetLazilyProvisionsOracle() {
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(null)));
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment(null)));
        UUID lazilyProvisionedOracleId = UUID.randomUUID();
        when(gitChangeProposalService.getOrCreateMainAgent(ENV_ID, USER_ID)).thenReturn(lazilyProvisionedOracleId);
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(lazilyProvisionedOracleId, USER_ID))
                .thenReturn(Optional.empty());
        when(chatExecutionService.startConversation(lazilyProvisionedOracleId, USER_ID, Map.of())).thenReturn(UUID.randomUUID());

        service.interact(PROJECT_ID, "main", null, USER_ID, "launch", null);

        verify(gitChangeProposalService).getOrCreateMainAgent(ENV_ID, USER_ID);
        verify(chatExecutionService).startConversation(lazilyProvisionedOracleId, USER_ID, Map.of());
    }

    @Test
    void noExplicitAgentIdRoutesAgainstThePostTrafficSplitEnvironmentNotTheSourceOne() {
        UUID sourceEnvId = ENV_ID;
        UUID targetEnvId = UUID.randomUUID();
        UUID targetMainAgentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(UUID.randomUUID()))); // source env has its own (unused) main agent
        when(trafficSplitResolver.resolveEnvironment(eq(sourceEnvId), eq(USER_ID))).thenReturn(targetEnvId);
        EnvironmentEntity targetEnv = EnvironmentEntity.builder()
                .id(targetEnvId).projectId(PROJECT_ID).name("target").branchName("target")
                .isDefault(false).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .mainAgentId(targetMainAgentId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(targetEnvId)).thenReturn(Optional.of(targetEnv));
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(targetMainAgentId, USER_ID))
                .thenReturn(Optional.empty());
        when(chatExecutionService.startConversation(targetMainAgentId, USER_ID, Map.of())).thenReturn(UUID.randomUUID());

        service.interact(PROJECT_ID, "main", null, USER_ID, "launch", null);

        verify(chatExecutionService).startConversation(targetMainAgentId, USER_ID, Map.of());
        // The source environment's own main agent must never be read/used once a split rerouted.
        verify(environmentRepository, never()).findById(sourceEnvId);
    }

    @Test
    void launchCreatingTheSessionSeedsItWithStateVariables() throws Exception {
        UUID agentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(agentId)));
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment(agentId)));
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(agentId, USER_ID))
                .thenReturn(Optional.empty());
        JsonNode variables = new ObjectMapper().readTree("{\"name\":\"Ada\"}");
        Map<String, JsonNode> validated = Map.of("name", TextNode.valueOf("Ada"));
        when(conversationStateService.validateForAgent(agentId, variables, "state.variables")).thenReturn(validated);

        service.interact(PROJECT_ID, "main", null, USER_ID, "launch", null, variables);

        verify(chatExecutionService).startConversation(agentId, USER_ID, validated);
        verify(conversationStateService, never()).merge(any(), any(), any(), any());
    }

    @Test
    void textOnAnExistingSessionMergesStateVariablesBeforeTheTurn() throws Exception {
        UUID agentId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(agentId)));
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment(agentId)));
        when(conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(agentId, USER_ID))
                .thenReturn(Optional.of(ConversationEntity.builder().id(conversationId).agentId(agentId).build()));
        JsonNode variables = new ObjectMapper().readTree("{\"plan\":\"pro\"}");
        Map<String, JsonNode> validated = Map.of("plan", TextNode.valueOf("pro"));
        when(conversationStateService.validateForAgent(agentId, variables, "state.variables")).thenReturn(validated);
        when(chatExecutionService.streamTurn(conversationId, "hi"))
                .thenReturn(reactor.core.publisher.Flux.just(new ChatEvent.DoneEvent("hello")));

        List<VoiceflowTrace> traces = service.interact(PROJECT_ID, "main", null, USER_ID, "text", "hi", variables);

        var order = inOrder(conversationStateService, chatExecutionService);
        order.verify(conversationStateService).merge(conversationId, validated, ActorType.SYSTEM, "runtime:" + USER_ID);
        order.verify(chatExecutionService).streamTurn(conversationId, "hi");
        verify(chatExecutionService, never()).startConversation(any(), any(), any());
        assertEquals("text", traces.get(0).type());
    }

    @Test
    void invalidStateVariablesFailBeforeAnyConversationIsCreated() throws Exception {
        UUID agentId = UUID.randomUUID();
        when(environmentRepository.findByProjectIdAndBranchName(PROJECT_ID, "main"))
                .thenReturn(Optional.of(environment(agentId)));
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment(agentId)));
        JsonNode variables = new ObjectMapper().readTree("{\"1bad\":true}");
        when(conversationStateService.validateForAgent(agentId, variables, "state.variables"))
                .thenThrow(new com.platform.application.validation.InvalidFieldException("state.variables.1bad", "bad"));

        assertThrows(IllegalArgumentException.class,
                () -> service.interact(PROJECT_ID, "main", null, USER_ID, "launch", null, variables));
        verify(chatExecutionService, never()).startConversation(any(), any(), any());
        verify(conversationRepository, never()).findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(any(), any());
    }
}
