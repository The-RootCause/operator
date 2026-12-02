package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.audit.AuditService;
import com.platform.application.environment.StateVariableService;
import com.platform.application.environment.StateVariableSummary;
import com.platform.application.validation.InvalidFieldException;
import com.platform.application.variables.ToolVariablesPortImpl;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Validation rules and merge semantics of {@link ConversationStateService}. */
class ConversationStateServiceTest {

    private static final UUID ENV_ID = UUID.randomUUID();
    private static final UUID CONVERSATION_ID = UUID.randomUUID();

    private final ObjectMapper objectMapper = new ObjectMapper();
    private StateVariableService declarations;
    private ConversationStateRepository stateRepository;
    private ToolVariablesPortImpl toolVariablesPort;
    private AuditService auditService;
    private ConversationStateService service;

    @BeforeEach
    void setUp() {
        declarations = mock(StateVariableService.class);
        stateRepository = mock(ConversationStateRepository.class);
        ConversationRepository conversationRepository = mock(ConversationRepository.class);
        toolVariablesPort = mock(ToolVariablesPortImpl.class);
        auditService = mock(AuditService.class);
        service = new ConversationStateService(declarations, stateRepository, conversationRepository,
                mock(AgentRepository.class), mock(EnvironmentRepository.class), mock(ProjectRepository.class),
                toolVariablesPort, auditService, objectMapper);
        when(declarations.listByEnvironment(ENV_ID)).thenReturn(List.of(
                declaration("customer_name", "STRING", null),
                declaration("tier", "NUMBER", objectMapper.getNodeFactory().numberNode(1))));
        when(conversationRepository.findById(CONVERSATION_ID)).thenReturn(Optional.of(
                ConversationEntity.builder().id(CONVERSATION_ID).environmentId(ENV_ID).build()));
    }

    private static StateVariableSummary declaration(String key, String type, JsonNode defaultValue) {
        return new StateVariableSummary(UUID.randomUUID(), ENV_ID, key, type, null, defaultValue, Instant.now(), Instant.now(), null);
    }

    private JsonNode json(String raw) throws Exception {
        return objectMapper.readTree(raw);
    }

    @Test
    void acceptsDeclaredKeysOfTheRightTypeUndeclaredKeysAndNulls() throws Exception {
        Map<String, JsonNode> validated = service.validate(ENV_ID,
                json("{\"customer_name\":\"Ada\",\"tier\":3,\"extra_flag\":{\"a\":[1]},\"_x\":null}"), "state");
        assertEquals(List.of("customer_name", "tier", "extra_flag", "_x"), List.copyOf(validated.keySet()));
        assertTrue(validated.get("_x").isNull());
        assertTrue(service.validate(ENV_ID, null, "state").isEmpty());
    }

    @Test
    void rejectsANonObject() {
        InvalidFieldException e = assertThrows(InvalidFieldException.class,
                () -> service.validate(ENV_ID, json("[1,2]"), "state"));
        assertEquals("state", e.field());
    }

    @Test
    void rejectsAnInvalidKeyWithThatKeysField() {
        InvalidFieldException e = assertThrows(InvalidFieldException.class,
                () -> service.validate(ENV_ID, json("{\"1st-name\":\"x\"}"), "state.variables"));
        assertEquals("state.variables.1st-name", e.field());
    }

    @Test
    void rejectsAValueOfTheWrongDeclaredType() {
        InvalidFieldException e = assertThrows(InvalidFieldException.class,
                () -> service.validate(ENV_ID, json("{\"tier\":\"gold\"}"), "state"));
        assertEquals("state.tier", e.field());
        assertTrue(e.getMessage().contains("NUMBER"), e.getMessage());
    }

    @Test
    void rejectsTooManyKeysAndTooManyBytes() {
        ObjectNode many = objectMapper.createObjectNode();
        for (int i = 0; i <= ConversationStateService.MAX_KEYS; i++) {
            many.put("k" + i, i);
        }
        assertEquals("state", assertThrows(InvalidFieldException.class,
                () -> service.validate(ENV_ID, many, "state")).field());

        ObjectNode big = objectMapper.createObjectNode();
        big.put("blob", "x".repeat(ConversationStateService.MAX_BYTES));
        InvalidFieldException e = assertThrows(InvalidFieldException.class, () -> service.validate(ENV_ID, big, "state"));
        assertEquals("state", e.field());
        assertTrue(e.getMessage().contains("bytes"));
    }

    @Test
    void mergeSetsChangedKeysDeletesNullsSkipsUnchangedAndAudits() {
        when(stateRepository.findById_ConversationId(CONVERSATION_ID)).thenReturn(List.of(
                ConversationStateEntity.builder().id(new ConversationStateId(CONVERSATION_ID, "same"))
                        .value(TextNode.valueOf("v")).build(),
                ConversationStateEntity.builder().id(new ConversationStateId(CONVERSATION_ID, "gone"))
                        .value(TextNode.valueOf("old")).build()));
        java.util.LinkedHashMap<String, JsonNode> entries = new java.util.LinkedHashMap<>();
        entries.put("same", TextNode.valueOf("v"));
        entries.put("gone", objectMapper.nullNode());
        entries.put("fresh", TextNode.valueOf("new"));

        service.merge(CONVERSATION_ID, entries, ActorType.USER, "user-1");

        verify(toolVariablesPort).saveConversationState(CONVERSATION_ID, Map.of("fresh", TextNode.valueOf("new")), "user-1");
        verify(toolVariablesPort).deleteConversationState(CONVERSATION_ID, List.of("gone"), "user-1");
        verify(auditService).record(eq(ActorType.USER), eq("user-1"), eq("conversation.state.update"),
                eq("conversation"), eq(CONVERSATION_ID), any(), any(), any(), any(), any(), any(), eq(ENV_ID));
    }

    @Test
    void unknownConversationIsNotFound() {
        assertThrows(java.util.NoSuchElementException.class, () -> service.getState(UUID.randomUUID()));
    }
}
