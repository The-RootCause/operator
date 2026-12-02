package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.platform.application.environment.StateVariableSummary;
import com.platform.application.function.FunctionHookService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.domain.GitProvider;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.entity.WriteMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ConversationStarter}: the conversation row, {@code CONVERSATION_INIT} trace, initial state
 * seeding (declared defaults &lt; caller state, {@code null} suppresses a default), then audit,
 * {@code conversation.started} webhook and, last, the {@code conversation.started} function hook.
 */
class ConversationStarterTest {

    private static final UUID AGENT_ID = UUID.randomUUID();
    private static final UUID ENV_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID CONVERSATION_ID = UUID.randomUUID();
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private ChatTestFixture fixture;
    private FunctionHookService hooks;
    private final List<AgentExecutionTraceEntity> traces = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        fixture = new ChatTestFixture();
        hooks = mock(FunctionHookService.class);
        fixture.functionHookService = hooks;
        when(fixture.agentRepository.findById(AGENT_ID)).thenReturn(Optional.of(AgentEntity.builder()
                .id(AGENT_ID).environmentId(ENV_ID).slug("oracle").filePath("agents/oracle/agent.yaml").name("Oracle")
                .syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        when(fixture.conversationRepository.save(any(ConversationEntity.class))).thenAnswer(inv -> {
            ConversationEntity conversation = inv.getArgument(0);
            conversation.setId(CONVERSATION_ID);
            return conversation;
        });
        when(fixture.agentExecutionTraceRepository.save(any(AgentExecutionTraceEntity.class))).thenAnswer(inv -> {
            AgentExecutionTraceEntity trace = inv.getArgument(0);
            trace.setId(UUID.randomUUID());
            traces.add(trace);
            return trace;
        });
        when(fixture.environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(EnvironmentEntity.builder()
                .id(ENV_ID).projectId(PROJECT_ID).name("main").branchName("main").isDefault(true).isProtected(false)
                .writeMode(WriteMode.DIRECT).protectionLevel("open").createdAt(Instant.now()).build()));
        when(fixture.projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(ProjectEntity.builder()
                .id(PROJECT_ID).organizationId(ORG_ID).name("proj").slug("proj").gitProvider(GitProvider.GITEA)
                .createdAt(Instant.now()).build()));
        when(fixture.stateVariableService.listByEnvironment(ENV_ID)).thenReturn(List.of(
                declaration("tier", JSON.textNode("free")),
                declaration("locale", JSON.textNode("en")),
                declaration("plain", null)));
    }

    @Test
    void seedsDefaultsUnderTheCallersStateThenAuditsWebhooksAndRunsTheHookLast() {
        Map<String, JsonNode> initial = new HashMap<>();
        initial.put("tier", JSON.textNode("gold"));
        initial.put("locale", JSON.nullNode());
        initial.put("extra", JSON.numberNode(3));

        UUID id = fixture.starter(fixture.lookup()).startConversation(AGENT_ID, "user-1", initial, null);

        assertEquals(CONVERSATION_ID, id);
        ArgumentCaptor<ConversationStateEntity> state = ArgumentCaptor.forClass(ConversationStateEntity.class);
        verify(fixture.conversationStateRepository, times(2)).save(state.capture());
        Map<String, JsonNode> seeded = new HashMap<>();
        state.getAllValues().forEach(s -> seeded.put(s.getId().getKey(), s.getValue()));
        assertEquals(Map.of("tier", JSON.textNode("gold"), "extra", JSON.numberNode(3)), seeded);

        AgentExecutionTraceEntity init = traces.get(0);
        assertEquals(SpanType.CONVERSATION_INIT, init.getSpanType());
        assertNull(init.getParentTraceId());
        assertEquals("main", init.getOutput().get("branch").asText());
        List<AgentExecutionTraceEntity> updates = traces.stream()
                .filter(t -> t.getSpanType() == SpanType.STATE_UPDATE).toList();
        assertEquals(2, updates.size());
        assertTrue(updates.stream().allMatch(t -> init.getId().equals(t.getParentTraceId())
                && "initial".equals(t.getOutput().get("source").asText())));

        InOrder order = inOrder(fixture.auditService, fixture.webhookDeliveryService, hooks);
        order.verify(fixture.auditService).record(any(), eq("user-1"), eq("conversation.start"), eq("conversation"),
                eq(CONVERSATION_ID), any(), any(), any(), any(), eq(ORG_ID), eq(PROJECT_ID), eq(ENV_ID));
        order.verify(fixture.webhookDeliveryService).deliver(eq(ENV_ID), eq("main"),
                eq(WebhookEventType.CONVERSATION_STARTED), anyMap(), eq(CONVERSATION_ID), eq(AGENT_ID));
        order.verify(hooks).onConversationStarted(CONVERSATION_ID);
    }

    @Test
    void environmentStartResolvesTheMainAgent() {
        UUID environmentId = UUID.randomUUID();
        when(fixture.gitChangeProposalService.getOrCreateMainAgent(environmentId, "user-1")).thenReturn(AGENT_ID);

        UUID id = fixture.service().startConversationForEnvironment(environmentId, "user-1");

        assertEquals(CONVERSATION_ID, id);
        ArgumentCaptor<ConversationStateEntity> state = ArgumentCaptor.forClass(ConversationStateEntity.class);
        verify(fixture.conversationStateRepository, times(2)).save(state.capture());
        assertTrue(state.getAllValues().stream().anyMatch(s -> "tier".equals(s.getId().getKey())
                && "free".equals(s.getValue().asText())));
    }

    private static StateVariableSummary declaration(String key, JsonNode defaultValue) {
        return new StateVariableSummary(UUID.randomUUID(), ENV_ID, key, "string", null, defaultValue,
                Instant.now(), Instant.now(), null);
    }
}
