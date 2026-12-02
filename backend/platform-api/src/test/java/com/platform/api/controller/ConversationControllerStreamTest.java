package com.platform.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.chat.routing.ActiveAgentService;
import com.platform.application.chat.ChatEvent;
import com.platform.application.chat.ChatExecutionService;
import com.platform.application.conversation.ConversationService;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.clock.SystemVariablesService;
import com.platform.application.state.StateShapeObservationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

/**
 * {@code GET /api/v1/conversations/{id}/messages/stream}: what an SSE client (the browser's
 * {@code EventSource}) decodes must be exactly the streamed token, leading spaces and newlines
 * included. Spring writes {@code data:<value>} and a client strips one space after the colon, so a
 * token {@code " world"} used to arrive as {@code "world"}.
 */
class ConversationControllerStreamTest {

    @Test
    @SuppressWarnings("unchecked")
    void tokensSurviveASpecCompliantSseParserExactly() throws Exception {
        ChatExecutionService chat = mock(ChatExecutionService.class);
        List<String> tokens = List.of("Hello", ",", " world", "\n", "  indented", "\n\n", "* item", " end ");
        List<ChatEvent> events = new ArrayList<>();
        tokens.forEach(t -> events.add(new ChatEvent.TokenEvent(t)));
        events.add(new ChatEvent.DoneEvent(String.join("", tokens)));
        when(chat.streamTurn(any(UUID.class), anyString())).thenReturn(Flux.fromIterable(events));

        ConversationController controller = new ConversationController(chat, mock(ConversationService.class),
                new ObjectMapper(), mock(ConversationStateService.class), mock(StateShapeObservationService.class),
                mock(SystemVariablesService.class), mock(ActiveAgentService.class), mock(ObjectProvider.class));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        MvcResult started = mvc.perform(get("/api/v1/conversations/" + UUID.randomUUID() + "/messages/stream")
                        .param("message", "hi"))
                .andExpect(request().asyncStarted())
                .andReturn();
        String raw = mvc.perform(asyncDispatch(started)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        List<String[]> frames = parse(raw);
        List<String> decodedTokens = frames.stream().filter(f -> f[0].equals("token")).map(f -> f[1]).toList();
        assertThat(decodedTokens).containsExactlyElementsOf(tokens);
        String done = frames.stream().filter(f -> f[0].equals("message.done")).findFirst().orElseThrow()[1];
        assertThat(new ObjectMapper().readTree(done).path("fullResponse").asText()).isEqualTo(String.join("", tokens));
    }

    @Test
    void fieldValueAddsTheOneSpaceTheSpecStripsOnEveryLine() {
        assertThat(ConversationController.sseFieldValue(" world")).isEqualTo("  world");
        assertThat(ConversationController.sseFieldValue("a\nb")).isEqualTo(" a\n b");
        assertThat(ConversationController.sseFieldValue("")).isEqualTo(" ");
    }

    /** The WHATWG event-stream parsing rules: one optional space after the colon is not part of the value. */
    private static List<String[]> parse(String raw) {
        List<String[]> frames = new ArrayList<>();
        String event = "message";
        StringBuilder data = null;
        for (String line : raw.split("\n", -1)) {
            if (line.isEmpty()) {
                if (data != null) {
                    frames.add(new String[] {event, data.toString()});
                }
                event = "message";
                data = null;
                continue;
            }
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String value = colon < 0 ? "" : line.substring(colon + 1);
            if (value.startsWith(" ")) {
                value = value.substring(1);
            }
            if (field.equals("event")) {
                event = value;
            } else if (field.equals("data")) {
                data = data == null ? new StringBuilder(value) : data.append('\n').append(value);
            }
        }
        return frames;
    }
}
