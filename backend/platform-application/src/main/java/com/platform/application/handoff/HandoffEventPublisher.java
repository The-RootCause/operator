package com.platform.application.handoff;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * In-process bus for live human-handoff events, so transports that hold an open connection to the
 * end user (the V4 Socket.IO server, the native chat SSE, a future V4 SSE long-poll) can push what
 * the human agent does without polling the transcript.
 *
 * <p>Published by {@link HumanHandoffService} for every state change and every message/file from the
 * human agent (inbound webhook), after the transcript row is committed. Delivery is synchronous on the
 * publisher's thread, best effort: a subscriber that throws is logged and skipped, and nothing is
 * buffered for a conversation nobody is subscribed to (the transcript is the durable record).
 *
 * <p>Usage: {@code try (var sub = publisher.subscribe(conversationId, event -> push(event.traces()))) {...}}.
 * Subscribers must not block; hand off to your own executor.
 */
public interface HandoffEventPublisher {

    /**
     * One live event.
     *
     * @param kind    {@code requested | started | message | file | ended | failed | relay_failed}
     * @param traces  the V4 traces ({@code {type, payload}}) a client should render for it
     * @param data    extra structured data (handoff id, status, agent, ...) for non-V4 consumers
     */
    record HandoffLiveEvent(UUID conversationId, String kind, List<Map<String, Object>> traces,
                            Map<String, Object> data, Instant at) {
    }

    /** A live subscription; {@link #close()} unsubscribes. */
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    Subscription subscribe(UUID conversationId, Consumer<HandoffLiveEvent> listener);

    void publish(HandoffLiveEvent event);
}
