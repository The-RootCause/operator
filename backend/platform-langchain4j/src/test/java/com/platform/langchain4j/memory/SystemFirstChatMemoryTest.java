package com.platform.langchain4j.memory;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.langchain4j.data.message.ChatMessageType.AI;
import static dev.langchain4j.data.message.ChatMessageType.SYSTEM;
import static dev.langchain4j.data.message.ChatMessageType.USER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Replays how a turn builds its memory: history from the database first, then AiServices adds the
 * system message, then the new user message.
 */
class SystemFirstChatMemoryTest {

    private static List<ChatMessageType> types(ChatMemory memory) {
        return memory.messages().stream().map(ChatMessage::type).toList();
    }

    /** Turn N: loaded history, then the system prompt, then the user's message (AiServices' order). */
    private static ChatMemory turn(List<ChatMessage> history, String system, String user, boolean systemFirst) {
        ChatMemory memory = MessageWindowChatMemory.withMaxMessages(50);
        history.forEach(memory::add);
        ChatMemory used = systemFirst ? SystemFirstChatMemory.wrap(memory) : memory;
        used.add(SystemMessage.from(system));
        used.add(UserMessage.from(user));
        return used;
    }

    @Test
    void withoutTheWrapperTheSystemMessageDriftsBehindHistory() {
        ChatMemory plain = turn(List.of(UserMessage.from("hi"), AiMessage.from("hello")), "Be brief.", "and now?", false);
        // The bug this class fixes: user, assistant, system, user.
        assertThat(types(plain)).containsExactly(USER, AI, SYSTEM, USER);
    }

    @Test
    void systemMessageIsFirstOnEveryTurn() {
        ChatMemory first = turn(List.of(), "Be brief.", "hi", true);
        assertThat(types(first)).containsExactly(SYSTEM, USER);

        ChatMemory second = turn(List.of(UserMessage.from("hi"), AiMessage.from("hello")), "Be brief.", "and now?", true);
        assertThat(types(second)).containsExactly(SYSTEM, USER, AI, USER);

        ChatMemory third = turn(List.of(UserMessage.from("hi"), AiMessage.from("hello"), UserMessage.from("and now?"),
                AiMessage.from("now this")), "Be brief.", "thanks", true);
        assertThat(types(third)).containsExactly(SYSTEM, USER, AI, USER, AI, USER);
        // Identical prefix across turns: the first message is the same system prompt each time.
        assertThat(second.messages().get(0)).isEqualTo(third.messages().get(0));
    }

    @Test
    void aChangedSystemPromptStillEndsUpFirstAndReplacesTheOldOne() {
        ChatMemory memory = SystemFirstChatMemory.wrap(MessageWindowChatMemory.withMaxMessages(50));
        memory.add(SystemMessage.from("v1"));
        memory.add(UserMessage.from("hi"));
        memory.add(AiMessage.from("hello"));
        memory.add(SystemMessage.from("v2"));
        memory.add(UserMessage.from("again"));

        assertThat(types(memory)).containsExactly(SYSTEM, USER, AI, USER);
        assertThat(((SystemMessage) memory.messages().get(0)).text()).isEqualTo("v2");
    }

    @Test
    void wrapIsIdempotentAndNullSafe() {
        ChatMemory wrapped = SystemFirstChatMemory.wrap(MessageWindowChatMemory.withMaxMessages(5));
        assertThat(SystemFirstChatMemory.wrap(wrapped)).isSameAs(wrapped);
        assertThat(SystemFirstChatMemory.wrap(null)).isNull();
    }
}
