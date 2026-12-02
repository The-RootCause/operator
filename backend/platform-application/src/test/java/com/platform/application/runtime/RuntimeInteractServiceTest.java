package com.platform.application.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.chat.ChatEvent;
import com.platform.application.chat.ChatExecutionService;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.chat.TurnExtras;
import com.platform.application.state.StateShapeObservationService;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeInteractServiceTest {

    final ObjectMapper json = new ObjectMapper();
    RuntimeSessionService sessions;
    ChatExecutionService chat;
    ConversationStateService state;
    HandoffPort handoff;
    RuntimeInteractService service;
    final com.platform.application.TestProviders.Settable<com.platform.application.function.FunctionHookService> functionHooks =
            com.platform.application.TestProviders.settable();
    RuntimeSessionPrincipal principal;

    @BeforeEach
    void setUp() {
        sessions = mock(RuntimeSessionService.class);
        chat = mock(ChatExecutionService.class);
        state = mock(ConversationStateService.class);
        handoff = mock(HandoffPort.class);
        when(state.validateForConversation(any(), any(), anyString())).thenReturn(Map.of());
        when(sessions.markLaunched(any())).thenReturn(true);
        service = new RuntimeInteractService(sessions, chat, state, mock(StateShapeObservationService.class),
                mock(RuntimeAttachmentService.class), handoff, mock(ConversationRepository.class),
                mock(AgentRepository.class), mock(ModelConfigRepository.class), mock(EnvironmentRepository.class), json,
                functionHooks);
        principal = new RuntimeSessionPrincipal(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "u1", "vf_sess_abcd");
    }

    RuntimeInteractService.Prepared prepare(String type, JsonNode payload, boolean debug) {
        return service.prepare(principal, new RuntimeInteractService.InteractRequest(type, payload, null, debug));
    }

    void turnEmits(ChatEvent... events) {
        when(chat.streamTurn(eq(principal.conversationId()), anyString(), any(TurnExtras.class)))
                .thenReturn(Flux.just(events));
    }

    @Test
    void stream_completionStartContentEnd_thenText_thenVisuals() {
        turnEmits(new ChatEvent.TokenEvent("Here "), new ChatEvent.TokenEvent("![cat](https://img.test/cat.png)"),
                new ChatEvent.ToolCallEndEvent("t1", "{\"type\":\"image\",\"url\":\"https://img.test/chart.png\"}", 3),
                new ChatEvent.DoneEvent("Here ![cat](https://img.test/cat.png)"));
        List<Map<String, Object>> traces = service.stream(prepare("text", TextNode.valueOf("hi"), false)).collectList().block();
        assertThat(traces).extracting(t -> t.get("type"))
                .containsExactly("completion", "completion", "completion", "completion", "text", "visual", "visual");
        assertThat(traces.get(0).get("payload")).isEqualTo(Map.of("state", "start"));
        assertThat(traces.get(1).get("payload")).isEqualTo(Map.of("state", "content", "content", "Here "));
        assertThat(traces.get(3).get("payload")).isEqualTo(Map.of("state", "end"));
        assertThat(traces.get(4).get("payload")).isEqualTo(Map.of("message", "Here ![cat](https://img.test/cat.png)"));
        assertThat(((Map<?, ?>) traces.get(5).get("payload")).get("image")).isEqualTo("https://img.test/cat.png");
        assertThat(((Map<?, ?>) traces.get(5).get("payload")).get("visualType")).isEqualTo("image");
        assertThat(((Map<?, ?>) traces.get(6).get("payload")).get("image")).isEqualTo("https://img.test/chart.png");
    }

    @Test
    void run_hasNoCompletionTraces_andDebugOnlyWhenAsked() {
        turnEmits(new ChatEvent.ToolCallStartEvent("t1", "lookup_order", "{}"),
                new ChatEvent.DelegationStartEvent("billing"),
                new ChatEvent.TokenEvent("ok"), new ChatEvent.DoneEvent("ok"));
        assertThat(service.run(prepare("text", TextNode.valueOf("hi"), false)))
                .extracting(t -> t.get("type")).containsExactly("text");
        assertThat(service.run(prepare("text", TextNode.valueOf("hi"), true)))
                .extracting(t -> t.get("type")).containsExactly("debug", "debug", "text");
    }

    @Test
    void failedTurn_yieldsAnErrorDebugTrace() {
        turnEmits(new ChatEvent.TokenEvent("par"), new ChatEvent.ErrorEvent("boom"));
        List<Map<String, Object>> traces = service.stream(prepare("text", TextNode.valueOf("hi"), false)).collectList().block();
        assertThat(traces).extracting(t -> t.get("type")).containsExactly("completion", "completion", "completion", "debug");
        assertThat(((Map<?, ?>) traces.get(3).get("payload")).get("level")).isEqualTo("error");
    }

    @Test
    void handoffEventTracesArePassedThrough() {
        turnEmits(new ChatEvent.HandoffEvent("requested",
                Map.of("traces", List.of(Map.of("type", "text", "payload", Map.of("message", "Connecting you"))))),
                new ChatEvent.DoneEvent(""));
        assertThat(service.run(prepare("text", TextNode.valueOf("human please"), false)))
                .extracting(t -> t.get("type")).containsExactly("text");
    }

    @Test
    void actionMapping_inputsSentToTheTurn() throws Exception {
        record Case(String type, String payload, String expectedInput) {
        }
        List<Case> cases = List.of(
                new Case("text", "\"hello\"", "hello"),
                new Case("event", "{\"event\":{\"name\":\"order_shipped\"},\"label\":\"Order shipped\"}", "[event: order_shipped] Order shipped"),
                new Case("intent", "{\"query\":\"where is my order\",\"intent\":{\"name\":\"track\"}}", "where is my order"),
                new Case("intent", "{\"intent\":{\"name\":\"track_order\"}}", "track_order"),
                new Case("action", "{\"label\":\"Talk to sales\"}", "Talk to sales"),
                new Case("no-reply", "null", "[user did not reply]"),
                new Case("dtmf", "\"1234\"", "DTMF: 1234"));
        for (Case c : cases) {
            RuntimeInteractService.Prepared prepared = prepare(c.type(), json.readTree(c.payload()), false);
            assertThat(prepared.turn().userText()).as(c.type()).isEqualTo(c.expectedInput());
            if (!"text".equals(c.type())) {
                assertThat(prepared.turn().extras().messageMetadata().path("v4Action").path("type").asText()).isEqualTo(c.type());
            }
        }
    }

    @Test
    void intentEntities_areMergedUnderEntities() throws Exception {
        when(state.getState(principal.conversationId())).thenReturn(Map.of());
        when(state.validateForConversation(eq(principal.conversationId()), any(), eq("action.payload")))
                .thenAnswer(inv -> Map.of("entities", ((JsonNode) inv.getArgument(1)).get("entities")));
        prepare("intent", json.readTree("{\"query\":\"q\",\"entities\":[{\"name\":\"city\",\"value\":\"Paris\"}]}"), false);
        verify(state).merge(eq(principal.conversationId()),
                eq(Map.of("entities", json.readTree("{\"city\":\"Paris\"}"))), any(), eq("runtime:vf_sess_abcd"));
    }

    @Test
    void launch_returnsTheConversationStartedMessagesAsTextTraces() {
        com.platform.application.function.FunctionHookService hooks =
                mock(com.platform.application.function.FunctionHookService.class);
        when(hooks.openingMessages(principal.conversationId())).thenReturn(List.of(
                new com.platform.application.function.FunctionHookService.OpeningMessage(UUID.randomUUID(),
                        "Hello! How can I help?", "a-greeting", java.time.Instant.now()),
                new com.platform.application.function.FunctionHookService.OpeningMessage(UUID.randomUUID(),
                        "This chat is recorded.", "b-notice", java.time.Instant.now())));
        functionHooks.set(hooks);

        RuntimeInteractService.Prepared launched = prepare("launch", null, false);

        assertThat(launched.hasTurn()).isFalse();
        assertThat(service.run(launched)).extracting(t -> t.get("type"), t -> ((Map<?, ?>) t.get("payload")).get("message"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("text", "Hello! How can I help?"),
                        org.assertj.core.groups.Tuple.tuple("text", "This chat is recorded."));
        verify(chat, never()).streamTurn(any(), anyString(), any(TurnExtras.class));
    }

    @Test
    void launch_secondLaunchIs409_andHasNoTraces() {
        RuntimeInteractService.Prepared first = prepare("launch", null, false);
        assertThat(first.hasTurn()).isFalse();
        assertThat(service.run(first)).isEmpty();
        when(sessions.markLaunched(principal.sessionId())).thenReturn(false);
        assertThatThrownBy(() -> prepare("launch", null, false))
                .isInstanceOfSatisfying(RuntimeApiException.class, e -> assertThat(e.status()).isEqualTo(409));
    }

    @Test
    void end_endsTheSession_withThePayloadReason_andEmitsAnEndTrace() throws Exception {
        RuntimeInteractService.Prepared prepared = prepare("end", json.readTree("{\"reason\":\"user_closed\"}"), false);
        verify(sessions).end(principal.sessionId(), "user_closed");
        assertThat(service.run(prepared)).containsExactly(Map.of("type", "end", "payload", Map.of()));
    }

    @Test
    void unknownAction_is400_andBadPayloads_are400WithField() {
        assertThatThrownBy(() -> prepare("speak", null, false))
                .isInstanceOfSatisfying(RuntimeApiException.class, e -> assertThat(e.field()).isEqualTo("action.type"));
        assertThatThrownBy(() -> prepare("text", null, false))
                .isInstanceOfSatisfying(RuntimeApiException.class, e -> assertThat(e.field()).isEqualTo("action.payload"));
        assertThatThrownBy(() -> prepare(null, null, false)).isInstanceOf(RuntimeApiException.class);
    }

    @Test
    void liveAgentHandoff_withoutIntegration_isHandoffNotConfigured() {
        when(handoff.isConfigured(principal.projectId())).thenReturn(false);
        assertThatThrownBy(() -> prepare("live-agent-handoff", json.createObjectNode().put("type", "message"), false))
                .isInstanceOf(HandoffPort.HandoffNotConfiguredException.class);
    }

    @Test
    void liveAgentHandoff_withIntegration_returnsThePortTraces() {
        when(handoff.isConfigured(principal.projectId())).thenReturn(true);
        when(handoff.handleAction(eq(principal.conversationId()), anyString(), any(), any()))
                .thenReturn(List.of(Map.of("type", "text", "payload", Map.of("message", "Connecting you…"))));
        assertThat(service.run(prepare("live-agent-handoff", json.createObjectNode().put("type", "message"), false)))
                .hasSize(1);
    }

    @Test
    void whileHandedOver_textIsRelayed_andTheAiDoesNotRun() {
        when(handoff.isHandedOver(principal.conversationId())).thenReturn(true);
        when(handoff.relayUserInput(eq(principal.conversationId()), anyString(), eq("are you there?"), eq(List.of()), any()))
                .thenReturn(List.of(Map.of("type", "debug", "payload", Map.of("message", "relayed"))));
        RuntimeInteractService.Prepared prepared = prepare("text", TextNode.valueOf("are you there?"), false);
        assertThat(prepared.hasTurn()).isFalse();
        assertThat(service.run(prepared)).hasSize(1);
        verify(chat, never()).streamTurn(any(), anyString(), any(TurnExtras.class));
    }
}
