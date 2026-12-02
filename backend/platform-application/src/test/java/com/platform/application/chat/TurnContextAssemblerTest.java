package com.platform.application.chat;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link TurnContextAssembler}'s chat-memory window. */
class TurnContextAssemblerTest {

    @Test
    void historyStartingWithAnAssistantMessageGetsTheNeutralOpenedMarker() {
        List<ChatMessage> history = List.of(
                AiMessage.from("Welcome! How can I help?"),
                UserMessage.from("hi"),
                AiMessage.from("Hello."));
        List<ChatMessage> memory = TurnContextAssembler.windowedMemory(history).messages();
        assertEquals(4, memory.size());
        assertEquals(ChatExecutionService.CONVERSATION_OPENED_MARKER, ((UserMessage) memory.get(0)).singleText());
        assertEquals("Welcome! How can I help?", ((AiMessage) memory.get(1)).text());

        List<ChatMessage> userFirst = List.of(UserMessage.from("hi"), AiMessage.from("Hello."));
        assertEquals(2, TurnContextAssembler.windowedMemory(userFirst).messages().size());

        // A long history whose window would start on an assistant message is shifted, never doubled.
        List<ChatMessage> longHistory = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            longHistory.add(i % 2 == 0 ? AiMessage.from("a" + i) : UserMessage.from("u" + i));
        }
        List<ChatMessage> window = TurnContextAssembler.windowedMemory(longHistory).messages();
        assertTrue(window.size() <= 19);
        assertTrue(window.get(0) instanceof UserMessage);
        assertTrue(window.stream().noneMatch(m -> m instanceof UserMessage u
                && ChatExecutionService.CONVERSATION_OPENED_MARKER.equals(u.singleText())));
    }
}
