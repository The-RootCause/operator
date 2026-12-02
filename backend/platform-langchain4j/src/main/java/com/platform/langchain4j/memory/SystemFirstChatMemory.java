package com.platform.langchain4j.memory;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.memory.ChatMemory;

import java.util.ArrayList;
import java.util.List;

/**
 * A {@link ChatMemory} view that always returns system messages first, in their stored order,
 * followed by every other message in its stored order.
 *
 * <p>Why: a turn's memory is rebuilt from {@code conversation_messages} (user, assistant, ...)
 * and only then does {@code AiServices} add the agent's system message. {@code MessageWindowChatMemory}
 * appends a system message it hasn't seen, so from turn 2 the request went out as
 * {@code user, assistant, system, user}. The prompt-cache breakpoint on {@code messages[0]} then
 * landed on a user message, and the provider's own prefix cache missed every turn because the
 * prefix (the system prompt) moved. With this view the request is {@code system, user, assistant,
 * user} on every turn, so the prefix is stable.
 *
 * <p>Writes go to the delegate unchanged (its windowing and system-message replacement still
 * apply); only {@link #messages()} reorders. Used by {@code AgentAssemblerImpl} when the model has
 * prompt caching on, so turns without caching keep their exact previous message order.
 */
public final class SystemFirstChatMemory implements ChatMemory {

    private final ChatMemory delegate;

    private SystemFirstChatMemory(ChatMemory delegate) {
        this.delegate = delegate;
    }

    /** Wraps {@code memory}; null stays null and an already-wrapped memory isn't wrapped twice. */
    public static ChatMemory wrap(ChatMemory memory) {
        if (memory == null || memory instanceof SystemFirstChatMemory) {
            return memory;
        }
        return new SystemFirstChatMemory(memory);
    }

    @Override
    public Object id() {
        return delegate.id();
    }

    @Override
    public void add(ChatMessage message) {
        delegate.add(message);
    }

    @Override
    public void set(Iterable<ChatMessage> messages) {
        delegate.set(messages);
    }

    @Override
    public List<ChatMessage> messages() {
        List<ChatMessage> stored = delegate.messages();
        List<ChatMessage> ordered = new ArrayList<>(stored.size());
        for (ChatMessage message : stored) {
            if (message instanceof SystemMessage) {
                ordered.add(message);
            }
        }
        for (ChatMessage message : stored) {
            if (!(message instanceof SystemMessage)) {
                ordered.add(message);
            }
        }
        return ordered;
    }

    @Override
    public void clear() {
        delegate.clear();
    }
}
