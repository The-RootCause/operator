package com.platform.application.conversation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationTurnState;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Covers {@link ConversationService#mergeMetadata}'s shallow key-set merge semantics and
 * {@link ConversationService}'s exposure of {@code currentState}/{@code metadata} on the
 * summary DTO — see the class javadoc for the full scaffold this backs.
 */
class ConversationServiceTest {

    private static final UUID CONVERSATION_ID = UUID.randomUUID();
    private static final UUID AGENT_ID = UUID.randomUUID();

    private ConversationRepository conversationRepository;
    private ConversationMessageRepository conversationMessageRepository;
    private AgentExecutionTraceRepository agentExecutionTraceRepository;
    private AgentRepository agentRepository;
    private ConversationService service;

    @BeforeEach
    void setUp() {
        conversationRepository = mock(ConversationRepository.class);
        conversationMessageRepository = mock(ConversationMessageRepository.class);
        agentExecutionTraceRepository = mock(AgentExecutionTraceRepository.class);
        ConversationStateRepository conversationStateRepository = mock(ConversationStateRepository.class);
        agentRepository = mock(AgentRepository.class);
        ObjectMapper objectMapper = new ObjectMapper();

        service = new ConversationService(
                conversationRepository, conversationMessageRepository, agentExecutionTraceRepository,
                conversationStateRepository, agentRepository, objectMapper,
                mock(com.platform.persistence.jpa.repository.ConversationHandoffEventRepository.class));

        when(conversationMessageRepository.findByConversationIdOrderByCreatedAtAsc(CONVERSATION_ID)).thenReturn(List.of());
        when(agentExecutionTraceRepository.findByConversationIdInAndSpanTypeOrderByStartedAtDesc(any(), any()))
                .thenReturn(List.of());
        AgentEntity agent = AgentEntity.builder()
                .id(AGENT_ID).environmentId(UUID.randomUUID()).slug("oracle").filePath("agents/oracle/agent.yaml")
                .name("Oracle").createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(AGENT_ID)).thenReturn(Optional.of(agent));
    }

    private static ConversationEntity conversationWithMetadata(Object metadataNode) {
        ObjectMapper mapper = new ObjectMapper();
        return ConversationEntity.builder()
                .id(CONVERSATION_ID).agentId(AGENT_ID).environmentId(UUID.randomUUID())
                .principalId("user-1").status("ACTIVE").currentState(ConversationTurnState.IDLE)
                .metadata(metadataNode == null ? null : mapper.valueToTree(metadataNode))
                .createdAt(Instant.now())
                .build();
    }

    @Test
    void mergeMetadataCreatesAnObjectWhenNoneExistedYet() {
        ConversationEntity conversation = conversationWithMetadata(null);
        when(conversationRepository.findById(CONVERSATION_ID)).thenReturn(Optional.of(conversation));
        when(conversationRepository.save(any(ConversationEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        ConversationService.ConversationSummary result =
                service.mergeMetadata(CONVERSATION_ID, Map.of("intent", "billing_question"));

        assertEquals("billing_question", result.metadata().get("intent").asText());
    }

    @Test
    void mergeMetadataShallowMergesPreservingUnrelatedExistingKeys() {
        ConversationEntity conversation = conversationWithMetadata(Map.of("intent", "billing_question", "priority", "low"));
        when(conversationRepository.findById(CONVERSATION_ID)).thenReturn(Optional.of(conversation));
        when(conversationRepository.save(any(ConversationEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        ConversationService.ConversationSummary result =
                service.mergeMetadata(CONVERSATION_ID, Map.of("priority", "high"));

        // The patched key wins...
        assertEquals("high", result.metadata().get("priority").asText());
        // ...but a key not named in the patch survives untouched (shallow key-SET merge, not a
        // whole-document replace).
        assertEquals("billing_question", result.metadata().get("intent").asText());
    }

    @Test
    void mergeMetadataThrowsForAnUnknownConversation() {
        when(conversationRepository.findById(CONVERSATION_ID)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class,
                () -> service.mergeMetadata(CONVERSATION_ID, Map.of("intent", "x")));
    }

    @Test
    void listByEnvironmentExposesCurrentStateAsPlainString() {
        ConversationEntity conversation = conversationWithMetadata(null);
        conversation.setCurrentState(ConversationTurnState.RUNNING);
        when(conversationRepository.findByEnvironmentId(conversation.getEnvironmentId())).thenReturn(List.of(conversation));

        List<ConversationService.ConversationSummary> result =
                service.listByEnvironment(conversation.getEnvironmentId(), null, 10);

        assertEquals(1, result.size());
        assertEquals("RUNNING", result.get(0).currentState());
    }

    @Test
    void guardrailRowsBecomeReplyCheckTimelineEvents() throws Exception {
        ConversationEntity conversation = conversationWithMetadata(null);
        when(conversationRepository.findById(CONVERSATION_ID)).thenReturn(Optional.of(conversation));
        ObjectMapper mapper = new ObjectMapper();
        UUID llmTrace = UUID.randomUUID();
        com.platform.persistence.jpa.entity.AgentExecutionTraceEntity row =
                com.platform.persistence.jpa.entity.AgentExecutionTraceEntity.builder()
                        .id(UUID.randomUUID()).conversationId(CONVERSATION_ID).agentId(AGENT_ID).parentTraceId(llmTrace)
                        .spanType(SpanType.GUARDRAIL).latencyMs(812).startedAt(Instant.now())
                        .output(mapper.readTree("""
                                {"outcome": "corrected", "checks": ["maxSentences"], "attempts": 1,
                                 "violations": [{"rule": "maxSentences", "message": "Too long."}], "finalViolations": [],
                                 "tokens": {"input": 150, "output": 12}}"""))
                        .build();
        when(agentExecutionTraceRepository.findByConversationId(CONVERSATION_ID)).thenReturn(List.of(row));

        List<TimelineEvent> events = service.getTimeline(CONVERSATION_ID).events();

        TimelineEvent.ReplyCheckEvent event = (TimelineEvent.ReplyCheckEvent) events.get(0);
        assertEquals("reply_check", event.type());
        assertEquals("corrected", event.outcome());
        assertEquals(1, event.attempts());
        assertEquals("maxSentences", event.violations().get(0).get("rule").asText());
        assertEquals(0, event.finalViolations().size());
        assertEquals(150, event.tokensIn());
        assertEquals(12, event.tokensOut());
        assertEquals(812, event.latencyMs());
        assertEquals(llmTrace, event.parentTraceId());
        assertEquals("oracle", event.agentSlug());
    }
}
