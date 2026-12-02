package com.platform.application.lifecycle;

import com.platform.application.runtime.RuntimeSessionEndedEvent;
import com.platform.persistence.jpa.repository.ConversationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Maps {@link RuntimeSessionEndedEvent} (V4 session end, every path) onto
 * {@link TranscriptLifecycleEvent}: {@code timeout} → {@code transcript.timeout}, anything else
 * ({@code end}, {@code replaced}) → {@code transcript.ended}. Never throws.
 */
@Component
public class TranscriptLifecycleBridge {

    private static final Logger log = LoggerFactory.getLogger(TranscriptLifecycleBridge.class);

    private final ConversationRepository conversations;
    private final ApplicationEventPublisher events;

    public TranscriptLifecycleBridge(ConversationRepository conversations, ApplicationEventPublisher events) {
        this.conversations = conversations;
        this.events = events;
    }

    @EventListener
    public void onSessionEnded(RuntimeSessionEndedEvent event) {
        try {
            if (event.conversationId() == null) {
                return;
            }
            conversations.findById(event.conversationId()).ifPresent(conversation -> events.publishEvent(
                    new TranscriptLifecycleEvent(conversation.getId(), conversation.getEnvironmentId(),
                            "timeout".equalsIgnoreCase(event.reason())
                                    ? TranscriptLifecycleEvent.TRANSCRIPT_TIMEOUT
                                    : TranscriptLifecycleEvent.TRANSCRIPT_ENDED,
                            event.reason())));
        } catch (RuntimeException e) {
            log.warn("Could not publish the transcript lifecycle event for session {}", event.sessionId(), e);
        }
    }
}
