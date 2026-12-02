package com.platform.application.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.langchain4j.observability.AgentInvocationSpanRegistry;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Covers {@code saveConversationState}'s new "debug should trace those too" behavior: a real,
 * append-only {@code STATE_UPDATE} trace row with a genuine {@code beforeValue} — the part that was
 * previously impossible (hardcoded {@code null}, see {@code TimelineEvent}'s old javadoc) — and
 * that a tracing failure never loses the underlying state write itself.
 */
class ToolVariablesPortImplTest {

    private final ConversationStateRepository conversationStateRepository = mock(ConversationStateRepository.class);
    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final AgentExecutionTraceRepository agentExecutionTraceRepository = mock(AgentExecutionTraceRepository.class);
    private final AgentInvocationSpanRegistry agentInvocationSpanRegistry = new AgentInvocationSpanRegistry();
    private final ObjectMapper objectMapper = new ObjectMapper();

    private ToolVariablesPortImpl port;
    private final UUID conversationId = UUID.randomUUID();
    private final UUID agentId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        port = new ToolVariablesPortImpl(
                null, conversationStateRepository, conversationRepository, agentExecutionTraceRepository,
                agentInvocationSpanRegistry, objectMapper, com.platform.application.TestProviders.empty());

        ConversationEntity conversation = ConversationEntity.builder().id(conversationId).agentId(agentId).build();
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(agentExecutionTraceRepository.findTopByConversationIdOrderByStartedAtDesc(conversationId))
                .thenReturn(Optional.empty());
    }

    @Test
    void firstWriteToAKey_recordsNullBeforeValue() {
        when(conversationStateRepository.findById(new ConversationStateId(conversationId, "bookings")))
                .thenReturn(Optional.empty());

        JsonNode afterValue = objectMapper.createArrayNode();
        port.saveConversationState(conversationId, Map.of("bookings", afterValue));

        ArgumentCaptor<AgentExecutionTraceEntity> captor = ArgumentCaptor.forClass(AgentExecutionTraceEntity.class);
        verify(agentExecutionTraceRepository).save(captor.capture());
        AgentExecutionTraceEntity trace = captor.getValue();
        assertEquals(SpanType.STATE_UPDATE, trace.getSpanType());
        assertEquals(agentId, trace.getAgentId());
        assertTrue(trace.getOutput().get("beforeValue").isNull());
        assertEquals(afterValue, trace.getOutput().get("afterValue"));
    }

    @Test
    void overwritingAnExistingKey_recordsTheRealPriorValue() {
        JsonNode oldValue = objectMapper.getNodeFactory().textNode("CONFIRMED");
        ConversationStateEntity existing = ConversationStateEntity.builder()
                .id(new ConversationStateId(conversationId, "status"))
                .value(oldValue)
                .build();
        when(conversationStateRepository.findById(new ConversationStateId(conversationId, "status")))
                .thenReturn(Optional.of(existing));

        JsonNode newValue = objectMapper.getNodeFactory().textNode("CANCELLED");
        port.saveConversationState(conversationId, Map.of("status", newValue));

        ArgumentCaptor<AgentExecutionTraceEntity> captor = ArgumentCaptor.forClass(AgentExecutionTraceEntity.class);
        verify(agentExecutionTraceRepository).save(captor.capture());
        JsonNode output = captor.getValue().getOutput();
        assertEquals("CONFIRMED", output.get("beforeValue").asText());
        assertEquals("CANCELLED", output.get("afterValue").asText());

        // The state write itself must always happen regardless of tracing.
        verify(conversationStateRepository).save(any());
    }

    @Test
    void stateWriteStillSucceeds_whenTheConversationsAgentCannotBeResolved() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.empty());
        when(conversationStateRepository.findById(any())).thenReturn(Optional.empty());

        port.saveConversationState(conversationId, Map.of("bookings", objectMapper.createArrayNode()));

        verify(conversationStateRepository).save(any());
        // No agentId resolvable -> AgentExecutionTraceEntity.agentId (NOT NULL) can't be populated,
        // so no trace row is ever saved -- but the state write above still went through.
        verify(agentExecutionTraceRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void nullOrEmptyWrites_areNoOps() {
        port.saveConversationState(null, Map.of("x", objectMapper.createArrayNode()));
        port.saveConversationState(conversationId, null);
        port.saveConversationState(conversationId, Map.of());

        verifyNoInteractions(conversationStateRepository);
        verifyNoInteractions(agentExecutionTraceRepository);
    }

    @Test
    void withNoActiveSpanForTheConversation_doesNotThrow() {
        // agentInvocationSpanRegistry has nothing registered for conversationId -- verifies the
        // "even for handover in observability as well" OTel wiring degrades gracefully rather than
        // NPEing when no agent/tool invocation is currently open.
        when(conversationStateRepository.findById(any())).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> port.saveConversationState(conversationId, Map.of("x", objectMapper.createArrayNode())));
    }
}
