package com.platform.application.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.platform.application.audit.AuditService;
import com.platform.application.authz.AgentAuthorizationService;
import com.platform.application.chat.routing.ActiveAgentService;
import com.platform.application.lifecycle.ConversationLifecycleService;
import com.platform.domain.GitProvider;
import com.platform.domain.Provider;
import com.platform.domain.SubagentEdge;
import com.platform.domain.SubagentEdgeMode;
import com.platform.domain.SyncStatus;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.assembly.ChatCallbacks;
import com.platform.langchain4j.assembly.DelegatableChild;
import com.platform.langchain4j.routing.TurnRouting;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import com.platform.persistence.jpa.entity.ConversationTurnState;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.mapper.AgentMapper;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The hop loop ({@link HopLoopRunner#streamTurn}, behind {@link ChatExecutionService#streamTurn};
 * docs/agent-routing.md): transfer within a turn, sticky active agent, return, one-shot direct-tool
 * agents, hop cap and its fallback, hop error attribution, {@code turn.started} and
 * {@code end_conversation}. The model
 * is {@link ModelFallbackRetryExecutor} (mocked); each test drives a hop by firing the routing sink the
 * assembled request carries and then the captured callbacks.
 */
class HopLoopRunnerTest {

    private static final UUID CONVERSATION_ID = UUID.randomUUID();
    private static final UUID ROOT_ID = UUID.randomUUID();
    private static final UUID BILLING_ID = UUID.randomUUID();
    private static final UUID HANDOFF_ID = UUID.randomUUID();
    private static final UUID MODEL_CONFIG_ID = UUID.randomUUID();
    private static final UUID ENV_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID ORG_ID = UUID.randomUUID();

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ConversationRepository conversationRepository;
    private AgentExecutionTraceRepository traceRepository;
    private ConversationMessageRepository messageRepository;
    private ConversationStateRepository stateRepository;
    private ModelFallbackRetryExecutor executor;
    private ConversationLifecycleService lifecycle;
    private ChatTestFixture fixture;
    private HopLoopRunner runner;
    private AtomicReference<ConversationEntity> conversationRef;
    private final List<ConversationMessageEntity> savedMessages = new CopyOnWriteArrayList<>();
    private final List<AgentExecutionTraceEntity> savedTraces = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        fixture = new ChatTestFixture();
        fixture.objectMapper = objectMapper;
        fixture.agentMapper = new AgentMapper() { };
        AgentRepository agentRepository = fixture.agentRepository;
        AgentMapper agentMapper = fixture.agentMapper;
        ModelConfigRepository modelConfigRepository = fixture.modelConfigRepository;
        AgentToolGrantRepository grants = fixture.agentToolGrantRepository;
        AgentKnowledgeBaseLinkRepository kbLinks = fixture.agentKnowledgeBaseLinkRepository;
        AgentAuthorizationService authz = fixture.agentAuthorizationService;
        conversationRepository = fixture.conversationRepository;
        messageRepository = fixture.conversationMessageRepository;
        traceRepository = fixture.agentExecutionTraceRepository;
        EnvironmentRepository environmentRepository = fixture.environmentRepository;
        ProjectRepository projectRepository = fixture.projectRepository;
        stateRepository = fixture.conversationStateRepository;
        executor = fixture.modelFallbackRetryExecutor;
        AuditService auditService = fixture.auditService;

        fixture.activeAgentService = new ActiveAgentService(conversationRepository, agentRepository, traceRepository,
                environmentRepository, projectRepository, auditService, objectMapper);
        lifecycle = mock(ConversationLifecycleService.class);
        fixture.lifecycleService = lifecycle;
        runner = fixture.hopLoopRunner();

        conversationRef = new AtomicReference<>(ConversationEntity.builder()
                .id(CONVERSATION_ID).agentId(ROOT_ID).environmentId(ENV_ID).principalId("user-1")
                .status("ACTIVE").currentState(ConversationTurnState.IDLE).createdAt(Instant.now()).build());
        when(conversationRepository.findById(CONVERSATION_ID)).thenAnswer(inv -> Optional.of(copyOf(conversationRef.get())));
        when(conversationRepository.save(any(ConversationEntity.class))).thenAnswer(inv -> {
            ConversationEntity saved = inv.getArgument(0);
            conversationRef.set(copyOf(saved));
            return saved;
        });

        agent(agentRepository, ROOT_ID, "front-desk", "Front desk", null);
        agent(agentRepository, BILLING_ID, "billing", "Billing", null);
        agent(agentRepository, HANDOFF_ID, "handoff", "Handoff", objectMapper.createObjectNode()
                .set("directTool", objectMapper.createObjectNode()
                        .put("tool", "request_human_handoff").put("message", "A colleague will take over.")));
        when(modelConfigRepository.findById(MODEL_CONFIG_ID)).thenReturn(Optional.of(ModelConfigEntity.builder()
                .id(MODEL_CONFIG_ID).projectId(PROJECT_ID).provider(Provider.OPENAI).modelName("gpt-4o-mini")
                .maxRetries(1).retryInitialDelayMs(1).retryBackoffMultiplier(1.0).build()));
        when(grants.findById_AgentId(any())).thenReturn(List.of());
        when(kbLinks.findById_AgentId(any())).thenReturn(List.of());
        DelegatableChild billingChild = new DelegatableChild(
                agentMapper.toDomain(agentRepository.findById(BILLING_ID).orElseThrow()),
                new SubagentEdge(ROOT_ID, BILLING_ID, true, true, true, null, null, SubagentEdgeMode.TRANSFER));
        when(authz.delegatableChildrenFor(ROOT_ID)).thenReturn(List.of(billingChild));
        when(authz.delegatableChildrenFor(BILLING_ID)).thenReturn(List.of());
        when(authz.delegatableChildrenFor(HANDOFF_ID)).thenReturn(List.of());

        when(messageRepository.save(any(ConversationMessageEntity.class))).thenAnswer(inv -> {
            ConversationMessageEntity message = inv.getArgument(0);
            message.setId(UUID.randomUUID());
            savedMessages.add(message);
            return message;
        });
        when(messageRepository.findByConversationIdOrderByCreatedAtAsc(CONVERSATION_ID)).thenAnswer(inv -> List.copyOf(savedMessages));
        when(traceRepository.save(any(AgentExecutionTraceEntity.class))).thenAnswer(inv -> {
            AgentExecutionTraceEntity entity = inv.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
                savedTraces.add(entity);
            }
            return entity;
        });
        when(stateRepository.findById(any())).thenReturn(Optional.empty());

        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main").isDefault(true).isProtected(false)
                .writeMode(WriteMode.DIRECT).protectionLevel("open").createdAt(Instant.now()).build()));
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(ProjectEntity.builder()
                .id(PROJECT_ID).organizationId(ORG_ID).name("proj").slug("proj").gitProvider(GitProvider.GITEA)
                .createdAt(Instant.now()).build()));
    }

    @Test
    void transferRunsTheTargetInTheSameTurnKeepsThePrefaceAndMakesItSticky() {
        List<ChatEvent> events = new CopyOnWriteArrayList<>();
        runner.streamTurn(CONVERSATION_ID, "where is my invoice?", TurnExtras.NONE).subscribe(events::add);

        ArgumentCaptor<AssemblyRequest> requests = ArgumentCaptor.forClass(AssemblyRequest.class);
        ArgumentCaptor<ChatCallbacks> callbacks = ArgumentCaptor.forClass(ChatCallbacks.class);
        verify(executor).chat(requests.capture(), eq("where is my invoice?"), callbacks.capture());
        AssemblyRequest first = requests.getValue();
        assertEquals(ROOT_ID, first.agent().id());
        assertNull(first.routing().caller(), "the root agent has no caller to return to");

        // Hop 1: a preface, then transfer_to_billing.
        callbacks.getValue().onPartialResponse("Let me get billing.");
        first.routing().sink().accept(new TurnRouting.Transfer(first.delegatableChildren().get(0).agent(), "invoice"));
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("Let me get billing.")).build());

        // Hop 2: billing answers the same user message, with root as its caller and the reason as input.
        verify(executor, timeout(3000).times(2)).chat(requests.capture(), eq("where is my invoice?"), callbacks.capture());
        AssemblyRequest second = requests.getAllValues().get(requests.getAllValues().size() - 1);
        assertEquals(BILLING_ID, second.agent().id());
        assertEquals(ROOT_ID, second.routing().caller().id());
        assertEquals("invoice", second.routing().promptInput().get("reason").asText());
        assertTrue(second.routing().conversationSections().get(0).text().contains("transferred to you by Front desk"));
        assertEquals(ROOT_ID, second.executionContext().ancestorLayers().get(0).agentId());
        assertTrue(second.chatMemory().messages().isEmpty(), "this turn's own rows are not replayed into the memory");

        callbacks.getValue().onPartialResponse("Your invoice is on its way.");
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("Your invoice is on its way.")).build());

        ChatEvent.DoneEvent done = awaitDone(events);
        assertEquals("Let me get billing.\n\nYour invoice is on its way.", done.fullResponse());
        assertTrue(events.stream().anyMatch(e -> e instanceof ChatEvent.AgentEvent a && a.phase().equals("transfer")));
        // Sticky: billing is now the active agent.
        assertNotNull(conversationRef.get().getActiveAgentStack());
        assertEquals(BILLING_ID.toString(), conversationRef.get().getActiveAgentStack().get(0).get("agentId").asText());
        // Each hop's text is its own attributed assistant message.
        List<ConversationMessageEntity> replies = savedMessages.stream().filter(m -> m.getRole().equals("assistant")).toList();
        assertEquals(2, replies.size());
        assertEquals("billing", replies.get(1).getMetadata().get("agent").get("slug").asText());
        assertTrue(savedTraces.stream().anyMatch(t -> t.getSpanType() == SpanType.AGENT_TRANSFER));
    }

    @Test
    void stickyAgentAnswersTheNextTurnAndReturnHandsBackToTheCaller() {
        conversationRef.get().setActiveAgentStack(objectMapper.createArrayNode().add(objectMapper.createObjectNode()
                .put("agentId", BILLING_ID.toString()).put("reason", "invoice").put("fromAgentId", ROOT_ID.toString())));
        List<ChatEvent> events = new CopyOnWriteArrayList<>();
        runner.streamTurn(CONVERSATION_ID, "thanks, something else", TurnExtras.NONE).subscribe(events::add);

        ArgumentCaptor<AssemblyRequest> requests = ArgumentCaptor.forClass(AssemblyRequest.class);
        ArgumentCaptor<ChatCallbacks> callbacks = ArgumentCaptor.forClass(ChatCallbacks.class);
        verify(executor).chat(requests.capture(), anyString(), callbacks.capture());
        AssemblyRequest first = requests.getValue();
        assertEquals(BILLING_ID, first.agent().id(), "the transferred-to agent stays active for later turns");
        assertEquals(ROOT_ID, first.routing().caller().id());
        assertEquals("invoice", first.routing().promptInput().get("reason").asText());

        first.routing().sink().accept(new TurnRouting.Return("not a billing topic"));
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("")).build());

        verify(executor, timeout(3000).times(2)).chat(requests.capture(), anyString(), callbacks.capture());
        AssemblyRequest second = requests.getAllValues().get(requests.getAllValues().size() - 1);
        assertEquals(ROOT_ID, second.agent().id());
        assertEquals("billing", second.routing().promptInput().get("returnedFrom").asText());
        callbacks.getValue().onPartialResponse("Sure, what else?");
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("Sure, what else?")).build());

        assertEquals("Sure, what else?", awaitDone(events).fullResponse());
        assertNull(conversationRef.get().getActiveAgentStack(), "back at the root");
        assertTrue(savedTraces.stream().anyMatch(t -> t.getSpanType() == SpanType.AGENT_RETURN));
    }

    @Test
    void directToolAgentIsOneShotAndRunsWithoutTheModelChain() {
        conversationRef.get().setActiveAgentStack(objectMapper.createArrayNode().add(objectMapper.createObjectNode()
                .put("agentId", HANDOFF_ID.toString()).put("fromAgentId", ROOT_ID.toString())));
        List<ChatEvent> events = new CopyOnWriteArrayList<>();
        runner.streamTurn(CONVERSATION_ID, "a human please", TurnExtras.NONE).subscribe(events::add);

        ArgumentCaptor<AssemblyRequest> request = ArgumentCaptor.forClass(AssemblyRequest.class);
        ArgumentCaptor<ChatCallbacks> callbacks = ArgumentCaptor.forClass(ChatCallbacks.class);
        verify(executor).chatSingle(request.capture(), eq("a human please"), any(), callbacks.capture());
        verify(executor, never()).chat(any(), anyString(), any());
        assertNull(request.getValue().modelConfig(), "a direct-tool agent needs no model config");

        callbacks.getValue().onPartialResponse("A colleague will take over.");
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("A colleague will take over.")).build());

        assertEquals("A colleague will take over.", awaitDone(events).fullResponse());
        assertNull(conversationRef.get().getActiveAgentStack(), "never sticky: the next turn goes back to the caller");
        assertTrue(events.stream().anyMatch(e -> e instanceof ChatEvent.AgentEvent a && a.phase().equals("return")
                && Boolean.TRUE.equals(a.data().get("oneShot"))));
        verify(executor, times(1)).chatSingle(any(), anyString(), any(), any());
    }

    @Test
    void endConversationStateKeyEndsTheConversationAfterTheReplyIsSaved() {
        when(stateRepository.findById(new ConversationStateId(CONVERSATION_ID, "end_conversation")))
                .thenReturn(Optional.of(ConversationStateEntity.builder()
                        .id(new ConversationStateId(CONVERSATION_ID, "end_conversation"))
                        .value(BooleanNode.TRUE).updatedAt(Instant.now()).build()));
        List<ChatEvent> events = new CopyOnWriteArrayList<>();
        runner.streamTurn(CONVERSATION_ID, "bye", TurnExtras.NONE).subscribe(events::add);
        ArgumentCaptor<ChatCallbacks> callbacks = ArgumentCaptor.forClass(ChatCallbacks.class);
        verify(executor).chat(any(), eq("bye"), callbacks.capture());
        callbacks.getValue().onPartialResponse("Goodbye!");
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("Goodbye!")).build());

        awaitDone(events);
        assertTrue(savedMessages.stream().anyMatch(m -> "Goodbye!".equals(m.getContent())));
        verify(lifecycle).end(eq(CONVERSATION_ID), eq("end_conversation"), anyString());
    }

    // ---- wave 2: turn.started hook, hop cap fallback, hop error attribution ----

    private com.platform.application.function.FunctionHookService installHooks() {
        com.platform.application.function.FunctionHookService hooks =
                mock(com.platform.application.function.FunctionHookService.class);
        when(hooks.onTurnStarted(any())).thenReturn(com.platform.application.function.FunctionHookService.TurnStartResult.NONE);
        fixture.functionHookService = hooks;
        runner = fixture.hopLoopRunner();
        return hooks;
    }

    @Test
    void turnStartedRunsOncePerUserTurnBeforeTheFirstModelCall_notPerHop() {
        com.platform.application.function.FunctionHookService hooks = installHooks();
        List<ChatEvent> events = new CopyOnWriteArrayList<>();
        runner.streamTurn(CONVERSATION_ID, "where is my invoice?", TurnExtras.NONE).subscribe(events::add);

        ArgumentCaptor<AssemblyRequest> requests = ArgumentCaptor.forClass(AssemblyRequest.class);
        ArgumentCaptor<ChatCallbacks> callbacks = ArgumentCaptor.forClass(ChatCallbacks.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(hooks, executor);
        order.verify(hooks).onTurnStarted(CONVERSATION_ID);
        order.verify(executor).chat(requests.capture(), anyString(), callbacks.capture());
        // the user message is already saved when the hook runs (transcript.messages[-1])
        assertTrue(savedMessages.stream().anyMatch(m -> "user".equals(m.getRole())));

        AssemblyRequest first = requests.getValue();
        first.routing().sink().accept(new TurnRouting.Transfer(first.delegatableChildren().get(0).agent(), "invoice"));
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("")).build());
        verify(executor, timeout(3000).times(2)).chat(requests.capture(), anyString(), callbacks.capture());
        callbacks.getValue().onPartialResponse("Here it is.");
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("Here it is.")).build());
        awaitDone(events);

        verify(hooks, times(1)).onTurnStarted(CONVERSATION_ID);
    }

    @Test
    void hopCapWithoutAnyTextRepliesWithTheNeutralFallbackAndRecordsTheMarker() {
        fixture.maxAgentHops = 1;
        fixture.hopCapFallbackMessage = "Please try again.";
        runner = fixture.hopLoopRunner();
        List<ChatEvent> events = new CopyOnWriteArrayList<>();
        runner.streamTurn(CONVERSATION_ID, "where is my invoice?", TurnExtras.NONE).subscribe(events::add);

        ArgumentCaptor<AssemblyRequest> requests = ArgumentCaptor.forClass(AssemblyRequest.class);
        ArgumentCaptor<ChatCallbacks> callbacks = ArgumentCaptor.forClass(ChatCallbacks.class);
        verify(executor).chat(requests.capture(), anyString(), callbacks.capture());
        AssemblyRequest first = requests.getValue();
        first.routing().sink().accept(new TurnRouting.Transfer(first.delegatableChildren().get(0).agent(), "invoice"));
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("")).build());

        assertEquals("Please try again.", awaitDone(events).fullResponse());
        verify(executor, times(1)).chat(any(), anyString(), any());
        assertTrue(events.stream().anyMatch(e -> e instanceof ChatEvent.TokenEvent t && t.token().equals("Please try again.")));
        ChatEvent.AgentEvent marker = events.stream()
                .filter(e -> e instanceof ChatEvent.AgentEvent a && a.phase().equals("hop_cap_reached"))
                .map(e -> (ChatEvent.AgentEvent) e).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, marker.data().get("fallback"));
        assertEquals(1, marker.data().get("maxHops"));
        ConversationMessageEntity reply = savedMessages.stream().filter(m -> "assistant".equals(m.getRole()))
                .findFirst().orElseThrow();
        assertEquals("Please try again.", reply.getContent());
        assertEquals("hop_cap_fallback", reply.getMetadata().get("source").asText());
        AgentExecutionTraceEntity capped = savedTraces.stream()
                .filter(t -> t.getSpanType() == SpanType.AGENT_TRANSFER).findFirst().orElseThrow();
        assertTrue(capped.getOutput().get("capped").asBoolean());
        assertTrue(capped.getOutput().get("hopCapReached").get("fallback").asBoolean());
        assertNull(conversationRef.get().getActiveAgentStack(), "a capped transfer is not applied");
    }

    @Test
    void hopCapFallbackPrefersTheLastHopAgentsRuntimeOption_thenTheRootsThenThePlatformDefault() {
        fixture.hopCapFallbackMessage = "Platform default.";
        runner = fixture.hopLoopRunner();
        java.util.function.Function<String, com.platform.domain.Agent> agentWith = message -> {
            com.platform.domain.Agent agent = org.mockito.Mockito.mock(com.platform.domain.Agent.class);
            org.mockito.Mockito.when(agent.runtime()).thenReturn(message == null ? null : objectMapper.createObjectNode()
                    .set("routing", objectMapper.createObjectNode().put("hopCapFallbackMessage", message)));
            return agent;
        };
        assertEquals("Billing fallback.", runner.hopCapFallbackFor(agentWith.apply("Billing fallback."),
                agentWith.apply("Root fallback.")));
        assertEquals("Root fallback.", runner.hopCapFallbackFor(agentWith.apply(null), agentWith.apply("Root fallback.")));
        assertEquals("Platform default.", runner.hopCapFallbackFor(agentWith.apply(null), null));
    }

    @Test
    void hopCapRepliesWithTheLastNonEmptyHopText() {
        fixture.maxAgentHops = 2;
        runner = fixture.hopLoopRunner();
        List<ChatEvent> events = new CopyOnWriteArrayList<>();
        runner.streamTurn(CONVERSATION_ID, "where is my invoice?", TurnExtras.NONE).subscribe(events::add);

        ArgumentCaptor<AssemblyRequest> requests = ArgumentCaptor.forClass(AssemblyRequest.class);
        ArgumentCaptor<ChatCallbacks> callbacks = ArgumentCaptor.forClass(ChatCallbacks.class);
        verify(executor).chat(requests.capture(), anyString(), callbacks.capture());
        AssemblyRequest first = requests.getValue();
        callbacks.getValue().onPartialResponse("Let me get billing.");
        first.routing().sink().accept(new TurnRouting.Transfer(first.delegatableChildren().get(0).agent(), "invoice"));
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("Let me get billing.")).build());

        verify(executor, timeout(3000).times(2)).chat(requests.capture(), anyString(), callbacks.capture());
        AssemblyRequest second = requests.getAllValues().get(requests.getAllValues().size() - 1);
        callbacks.getValue().onPartialResponse("Billing here, one moment.");
        second.routing().sink().accept(new TurnRouting.Return("needs the front desk"));
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("Billing here, one moment.")).build());

        assertEquals("Billing here, one moment.", awaitDone(events).fullResponse());
        assertTrue(events.stream().anyMatch(e -> e instanceof ChatEvent.AgentEvent a && a.phase().equals("hop_cap_reached")
                && Boolean.FALSE.equals(a.data().get("fallback"))));
        assertTrue(savedMessages.stream().noneMatch(m -> m.getMetadata() != null && m.getMetadata().has("source")));
    }

    @Test
    void anErrorInALaterHopIsAttributedToThatHopsAgent() {
        when(traceRepository.findById(any())).thenAnswer(inv -> savedTraces.stream()
                .filter(t -> t.getId().equals(inv.getArgument(0))).findFirst());
        List<ChatEvent> events = new CopyOnWriteArrayList<>();
        runner.streamTurn(CONVERSATION_ID, "where is my invoice?", TurnExtras.NONE).subscribe(events::add);

        ArgumentCaptor<AssemblyRequest> requests = ArgumentCaptor.forClass(AssemblyRequest.class);
        ArgumentCaptor<ChatCallbacks> callbacks = ArgumentCaptor.forClass(ChatCallbacks.class);
        verify(executor).chat(requests.capture(), anyString(), callbacks.capture());
        AssemblyRequest first = requests.getValue();
        first.routing().sink().accept(new TurnRouting.Transfer(first.delegatableChildren().get(0).agent(), "invoice"));
        callbacks.getValue().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("")).build());
        verify(executor, timeout(3000).times(2)).chat(requests.capture(), anyString(), callbacks.capture());
        callbacks.getValue().onFinalError(new IllegalStateException("model unavailable"));

        long deadline = System.currentTimeMillis() + 3000;
        ChatEvent.ErrorEvent error = null;
        while (error == null && System.currentTimeMillis() < deadline) {
            error = events.stream().filter(e -> e instanceof ChatEvent.ErrorEvent).map(e -> (ChatEvent.ErrorEvent) e)
                    .findFirst().orElse(null);
            Thread.onSpinWait();
        }
        assertNotNull(error, "an error event");
        assertEquals("billing", error.agent().get("slug"));
        assertEquals(BILLING_ID.toString(), error.agent().get("id"));
        assertEquals(2, error.hop());
        AgentExecutionTraceEntity billingCall = savedTraces.stream()
                .filter(t -> t.getSpanType() == SpanType.LLM_CALL && BILLING_ID.equals(t.getAgentId()))
                .findFirst().orElseThrow();
        assertEquals("model unavailable", billingCall.getError());
    }

    private void agent(AgentRepository repository, UUID id, String slug, String name, com.fasterxml.jackson.databind.JsonNode runtime) {
        AgentEntity entity = AgentEntity.builder()
                .id(id).environmentId(ENV_ID).slug(slug).filePath("agents/" + slug + "/agent.yaml").name(name)
                .instructionsText("You are " + name + ".").sharedInstructionsText(slug.equals("front-desk") ? "Be brief." : null)
                .modelConfigId(MODEL_CONFIG_ID).runtimeOptions(runtime)
                .syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(repository.findById(id)).thenReturn(Optional.of(entity));
    }

    private static ChatEvent.DoneEvent awaitDone(List<ChatEvent> events) {
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            for (ChatEvent event : events) {
                if (event instanceof ChatEvent.DoneEvent done) {
                    return done;
                }
                if (event instanceof ChatEvent.ErrorEvent error) {
                    throw new AssertionError("turn failed: " + error.message());
                }
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("no message.done within 3s: " + events);
    }

    private static ConversationEntity copyOf(ConversationEntity source) {
        return ConversationEntity.builder()
                .id(source.getId()).agentId(source.getAgentId()).environmentId(source.getEnvironmentId())
                .principalId(source.getPrincipalId()).status(source.getStatus())
                .currentState(source.getCurrentState()).metadata(source.getMetadata())
                .activeAgentStack(source.getActiveAgentStack())
                .createdAt(source.getCreatedAt()).build();
    }
}
