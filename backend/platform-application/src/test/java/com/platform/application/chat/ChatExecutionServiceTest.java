package com.platform.application.chat;

import com.platform.application.authz.AgentAuthorizationService;
import com.platform.domain.GitProvider;
import com.platform.domain.Provider;
import com.platform.domain.SyncStatus;
import com.platform.langchain4j.assembly.ChatCallbacks;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationTurnState;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.mapper.AgentMapper;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the five real {@code conversations.current_state} transition sites inside
 * {@link ChatExecutionService#streamTurn} ({@link HopLoopRunner}, {@link TurnStreamObserver},
 * {@link TurnPersistence#completeTurn}/{@link TurnPersistence#persistTurnError}) —
 * see {@link ConversationTurnState}'s javadoc for the full state table. {@code
 * ModelFallbackRetryExecutor} is mocked so the test drives the turn's lifecycle directly by
 * invoking the captured {@link ChatCallbacks} rather than exercising a real LLM call; every other
 * collaborator the assembly path touches is mocked too (via {@link ChatTestFixture}), matching this module's
 * established "no Spring context / embedded Postgres" convention (see
 * {@code GitChangeProposalServiceTest}'s own javadoc).
 */
class ChatExecutionServiceTest {

    private static final UUID CONVERSATION_ID = UUID.randomUUID();
    private static final UUID AGENT_ID = UUID.randomUUID();
    private static final UUID MODEL_CONFIG_ID = UUID.randomUUID();
    private static final UUID ENV_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID ORG_ID = UUID.randomUUID();

    private ConversationRepository conversationRepository;
    private AgentExecutionTraceRepository agentExecutionTraceRepository;
    private ModelFallbackRetryExecutor modelFallbackRetryExecutor;
    private ChatExecutionService service;

    private AtomicReference<ConversationEntity> conversationRef;

    @BeforeEach
    void setUp() {
        ChatTestFixture fixture = new ChatTestFixture();
        AgentRepository agentRepository = fixture.agentRepository;
        AgentMapper agentMapper = fixture.agentMapper;
        ModelConfigRepository modelConfigRepository = fixture.modelConfigRepository;
        AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository = fixture.agentKnowledgeBaseLinkRepository;
        AgentToolGrantRepository agentToolGrantRepository = fixture.agentToolGrantRepository;
        AgentAuthorizationService agentAuthorizationService = fixture.agentAuthorizationService;
        conversationRepository = fixture.conversationRepository;
        ConversationMessageRepository conversationMessageRepository = fixture.conversationMessageRepository;
        agentExecutionTraceRepository = fixture.agentExecutionTraceRepository;
        EnvironmentRepository environmentRepository = fixture.environmentRepository;
        ProjectRepository projectRepository = fixture.projectRepository;
        modelFallbackRetryExecutor = fixture.modelFallbackRetryExecutor;
        service = fixture.service();

        // -- Conversation row. findById returns a FRESH COPY each time (not the same shared
        // instance) so that each save() call's recorded argument is a distinct snapshot of the
        // state at that point in time -- otherwise Mockito's argThat matchers would all re-evaluate
        // against whatever the single shared, mutated-in-place object holds by the time verify()
        // runs, making every past invocation look like it matched the LATEST state. --
        conversationRef = new AtomicReference<>(ConversationEntity.builder()
                .id(CONVERSATION_ID).agentId(AGENT_ID).environmentId(ENV_ID).principalId("user-1")
                .status("ACTIVE").currentState(ConversationTurnState.IDLE).createdAt(Instant.now()).build());
        when(conversationRepository.findById(CONVERSATION_ID)).thenAnswer(inv -> Optional.of(copyOf(conversationRef.get())));
        when(conversationRepository.save(any(ConversationEntity.class))).thenAnswer(inv -> {
            ConversationEntity saved = inv.getArgument(0);
            conversationRef.set(copyOf(saved));
            return saved;
        });

        // -- Agent / model config assembly chain. --
        AgentEntity agentEntity = AgentEntity.builder()
                .id(AGENT_ID).environmentId(ENV_ID).slug("oracle").filePath("agents/oracle/agent.yaml")
                .name("Oracle").modelConfigId(MODEL_CONFIG_ID).syncStatus(SyncStatus.CLEAN)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(AGENT_ID)).thenReturn(Optional.of(agentEntity));
        when(agentMapper.toDomain(agentEntity)).thenReturn(new com.platform.domain.Agent(AGENT_ID, ENV_ID, "oracle", "agents/oracle/agent.yaml", "Oracle", "desc", "instructions", null, null,
                MODEL_CONFIG_ID, null, null, null, null, null, SyncStatus.CLEAN, Instant.now(), Instant.now(), null));
        ModelConfigEntity modelConfigEntity = ModelConfigEntity.builder()
                .id(MODEL_CONFIG_ID).projectId(PROJECT_ID).provider(Provider.OPENAI).modelName("gpt-4o-mini")
                .maxRetries(3).retryInitialDelayMs(500).retryBackoffMultiplier(2.0).build();
        when(modelConfigRepository.findById(MODEL_CONFIG_ID)).thenReturn(Optional.of(modelConfigEntity));

        when(agentToolGrantRepository.findById_AgentId(AGENT_ID)).thenReturn(List.of());
        when(agentKnowledgeBaseLinkRepository.findById_AgentId(AGENT_ID)).thenReturn(List.of());
        when(agentAuthorizationService.delegatableChildrenFor(AGENT_ID)).thenReturn(List.of());
        when(conversationMessageRepository.findByConversationIdOrderByCreatedAtAsc(CONVERSATION_ID)).thenReturn(List.of());

        // -- Trace-row persistence: assign a generated id on first save, like a real DB would. --
        when(agentExecutionTraceRepository.save(any(AgentExecutionTraceEntity.class))).thenAnswer(inv -> {
            AgentExecutionTraceEntity entity = inv.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            return entity;
        });

        // -- Environment/project, for the audit/webhook scope resolution every turn does. --
        EnvironmentEntity environment = EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .createdAt(Instant.now()).build();
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment));
        ProjectEntity project = ProjectEntity.builder()
                .id(PROJECT_ID).organizationId(ORG_ID).name("proj").slug("proj")
                .gitProvider(GitProvider.GITEA).githubRepoOwner("platform-bot").githubRepoName("test-repo")
                .createdAt(Instant.now()).build();
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));

        doNothing().when(modelFallbackRetryExecutor).chat(any(), anyString(), any());
    }

    /** Subscribes to the turn's Flux (triggering its synchronous setup) and returns the captured callbacks. */
    private ChatCallbacks startTurnAndCaptureCallbacks() {
        service.streamTurn(CONVERSATION_ID, "hello").subscribe();
        ArgumentCaptor<ChatCallbacks> captor = ArgumentCaptor.forClass(ChatCallbacks.class);
        verify(modelFallbackRetryExecutor).chat(any(), eq("hello"), captor.capture());
        return captor.getValue();
    }

    @Test
    void turnStartSetsRunningBeforeTheModelCallAndToolLifecycleWalksThroughWaitingAndBackToRunning() {
        ChatCallbacks callbacks = startTurnAndCaptureCallbacks();

        // Transition 1/5: RUNNING, synchronously, before the model call.
        assertEquals(ConversationTurnState.RUNNING, conversationRef.get().getCurrentState());

        ToolExecutionRequest toolRequest = ToolExecutionRequest.builder().name("lookup_order").arguments("{}").build();
        callbacks.beforeToolExecution(BeforeToolExecution.builder().request(toolRequest).invocationContext(testInvocationContext()).build());

        // Transition 2/5: WAITING_ON_TOOL for a non-delegation tool call.
        verify(conversationRepository, timeout(2000))
                .save(argMatchingState(ConversationTurnState.WAITING_ON_TOOL));

        ToolExecution toolExecution = ToolExecution.builder().request(toolRequest).result("42 items")
                .invocationContext(testInvocationContext()).build();
        callbacks.onToolExecuted(toolExecution);

        // Transition 3/5: back to RUNNING once the tool call returns.
        verify(agentExecutionTraceRepository, timeout(2000).times(1))
                .save(org.mockito.ArgumentMatchers.argThat(t -> t.getSpanType() == com.platform.persistence.jpa.entity.SpanType.TOOL_CALL));
        verify(conversationRepository, timeout(2000).atLeast(2))
                .save(argMatchingState(ConversationTurnState.RUNNING));

        callbacks.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("here you go")).build());

        // Transition 4/5: IDLE once the turn completes.
        verify(conversationRepository, timeout(2000)).save(argMatchingState(ConversationTurnState.IDLE));
    }

    @Test
    void delegationToolCallSetsDelegatingNotWaitingOnTool() {
        ChatCallbacks callbacks = startTurnAndCaptureCallbacks();

        ToolExecutionRequest delegateRequest =
                ToolExecutionRequest.builder().name("delegate_to_billing_agent").arguments("{}").build();
        callbacks.beforeToolExecution(BeforeToolExecution.builder().request(delegateRequest).invocationContext(testInvocationContext()).build());

        // Transition 2/5 (delegation branch): DELEGATING, not WAITING_ON_TOOL.
        verify(conversationRepository, timeout(2000)).save(argMatchingState(ConversationTurnState.DELEGATING));
    }

    @Test
    void turnErrorSetsErroredState() {
        ChatCallbacks callbacks = startTurnAndCaptureCallbacks();

        callbacks.onFinalError(new RuntimeException("model unavailable"));

        // Transition 5/5: ERRORED for a turn that ultimately fails.
        verify(conversationRepository, timeout(2000)).save(argMatchingState(ConversationTurnState.ERRORED));
    }

    private static ConversationEntity argMatchingState(ConversationTurnState state) {
        return org.mockito.ArgumentMatchers.argThat(c -> c != null && c.getCurrentState() == state);
    }

    private static ConversationEntity copyOf(ConversationEntity source) {
        return ConversationEntity.builder()
                .id(source.getId()).agentId(source.getAgentId()).environmentId(source.getEnvironmentId())
                .principalId(source.getPrincipalId()).status(source.getStatus())
                .currentState(source.getCurrentState()).metadata(source.getMetadata())
                .createdAt(source.getCreatedAt()).build();
    }

    /** langchain4j 1.20.0's {@code BeforeToolExecution}/{@code ToolExecution} both require a non-null {@code InvocationContext}. */
    private static InvocationContext testInvocationContext() {
        return InvocationContext.builder()
                .invocationId(UUID.randomUUID())
                .interfaceName("Assistant")
                .methodName("chat")
                .methodArguments(List.of())
                .chatMemoryId(CONVERSATION_ID)
                .invocationParameters(new InvocationParameters())
                .timestampNow()
                .build();
    }
}
