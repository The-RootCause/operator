package com.platform.application.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.platform.application.lifecycle.ConversationLifecycleService;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@link TurnPersistence}'s {@code end_conversation} handling (docs/functions.md). */
class TurnPersistenceTest {

    private static final UUID CONVERSATION_ID = UUID.randomUUID();

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ChatTestFixture fixture;
    private ConversationLifecycleService lifecycle;

    @BeforeEach
    void setUp() {
        fixture = new ChatTestFixture();
        lifecycle = mock(ConversationLifecycleService.class);
        fixture.lifecycleService = lifecycle;
        when(fixture.conversationStateRepository.findById(any())).thenReturn(Optional.empty());
    }

    @Test
    void falsyEndConversationDoesNothing() {
        assertTrue(TurnPersistence.isTruthy(BooleanNode.TRUE));
        assertTrue(TurnPersistence.isTruthy(objectMapper.getNodeFactory().textNode("yes")));
        assertTrue(TurnPersistence.isTruthy(objectMapper.getNodeFactory().numberNode(1)));
        assertTrue(!TurnPersistence.isTruthy(objectMapper.getNodeFactory().textNode("false")));
        assertTrue(!TurnPersistence.isTruthy(BooleanNode.FALSE));
        assertTrue(!TurnPersistence.isTruthy(null));
        fixture.persistence().honourEndConversation(CONVERSATION_ID);
        verify(lifecycle, never()).end(any(), any(), any());
    }

    @Test
    void truthyEndConversationEndsThroughTheLifecycleService_andIsSkippedWithoutOne() {
        ConversationStateId key = new ConversationStateId(CONVERSATION_ID, ChatExecutionService.END_CONVERSATION_STATE_KEY);
        when(fixture.conversationStateRepository.findById(key)).thenReturn(Optional.of(ConversationStateEntity.builder()
                .id(key).value(objectMapper.getNodeFactory().textNode("yes")).updatedAt(Instant.now()).build()));

        fixture.persistence().honourEndConversation(CONVERSATION_ID);
        verify(lifecycle).end(eq(CONVERSATION_ID), eq("end_conversation"), anyString());

        fixture.lifecycleService = null; // bean absent: nothing to call, never fails
        fixture.persistence().honourEndConversation(CONVERSATION_ID);
    }
}
