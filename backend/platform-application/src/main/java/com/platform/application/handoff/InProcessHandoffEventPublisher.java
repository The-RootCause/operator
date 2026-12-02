package com.platform.application.handoff;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;

/** Default {@link HandoffEventPublisher}: per-conversation listener sets in memory (single node). */
@Component
public class InProcessHandoffEventPublisher implements HandoffEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(InProcessHandoffEventPublisher.class);

    private final Map<UUID, Set<Consumer<HandoffLiveEvent>>> listeners = new ConcurrentHashMap<>();

    @Override
    public Subscription subscribe(UUID conversationId, Consumer<HandoffLiveEvent> listener) {
        listeners.computeIfAbsent(conversationId, id -> new CopyOnWriteArraySet<>()).add(listener);
        return () -> listeners.computeIfPresent(conversationId, (id, set) -> {
            set.remove(listener);
            return set.isEmpty() ? null : set;
        });
    }

    @Override
    public void publish(HandoffLiveEvent event) {
        Set<Consumer<HandoffLiveEvent>> set = listeners.get(event.conversationId());
        if (set == null) {
            return;
        }
        for (Consumer<HandoffLiveEvent> listener : set) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                log.warn("Handoff event subscriber failed for conversation {}: {}", event.conversationId(), e.toString());
            }
        }
    }

    /** Listener count, for tests. */
    int subscriberCount(UUID conversationId) {
        Set<Consumer<HandoffLiveEvent>> set = listeners.get(conversationId);
        return set == null ? 0 : set.size();
    }
}
