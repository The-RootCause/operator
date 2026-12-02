package com.platform.application.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.handoff.HandoffEventPublisher.HandoffLiveEvent;
import com.platform.application.runtime.RuntimeFileRef;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationHandoffEntity;
import com.platform.persistence.jpa.entity.ConversationHandoffEventEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.repository.ConversationHandoffEventRepository;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.function.Function;

import static com.platform.application.handoff.HandoffSupport.agentMap;
import static com.platform.application.handoff.HandoffSupport.fileMap;
import static com.platform.application.handoff.HumanHandoffService.HANDED_OVER;
import static com.platform.application.handoff.HumanHandoffService.ROLE_NOTICE;

/**
 * The handoff's local side effects, each its own repository write (no surrounding transaction):
 * the conversation status flip, transcript notices, the {@code conversation_handoff_events}
 * timeline, the live bus ({@link HandoffEventPublisher}) and the handoff spans ({@link HandoffTracing}).
 */
@Component
public class HandoffRecorder {

    private static final Logger log = LoggerFactory.getLogger(HandoffRecorder.class);

    private final ConversationRepository conversationRepository;
    private final ConversationMessageRepository messageRepository;
    private final ConversationHandoffEventRepository handoffEventRepository;
    private final HandoffEventPublisher publisher;
    private final ObjectMapper objectMapper;
    /** Absent (plain unit tests) → spans are no-ops. */
    private final ObjectProvider<HandoffTracing> tracing;

    public HandoffRecorder(ConversationRepository conversationRepository, ConversationMessageRepository messageRepository,
                           ConversationHandoffEventRepository handoffEventRepository, HandoffEventPublisher publisher,
                           ObjectMapper objectMapper, ObjectProvider<HandoffTracing> tracing) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.handoffEventRepository = handoffEventRepository;
        this.publisher = publisher;
        this.objectMapper = objectMapper;
        this.tracing = tracing;
    }

    HandoffTracing tracing() {
        return tracing.getIfAvailable(HandoffTracing::noop);
    }

    /**
     * Runs {@code body} in a handoff span for {@code handoff}'s conversation ({@code session.id}),
     * environment and project (routing + secret redaction), with the handoff's attributes set
     * before and after {@code body} runs.
     */
    <T> T traceHandoff(String spanName, ConversationHandoffEntity handoff, Function<HandoffTracing.Op, T> body) {
        HandoffTracing.Target target = conversationRepository.findById(handoff.getConversationId())
                .map(c -> new HandoffTracing.Target(c.getId(), c.getEnvironmentId(), handoff.getProjectId(), c.getPrincipalId()))
                .orElse(new HandoffTracing.Target(handoff.getConversationId(), null, handoff.getProjectId(), null));
        return tracing().trace(spanName, target, op -> {
            op.handoff(handoff);
            T result = body.apply(op);
            op.handoff(handoff);
            return result;
        });
    }

    ConversationEntity conversation(UUID conversationId) {
        return conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found: " + conversationId));
    }

    /** Flips ACTIVE ↔ HANDED_OVER; never touches a conversation in any other status (e.g. ENDED). */
    void setConversationStatus(UUID conversationId, String status) {
        conversationRepository.findById(conversationId).ifPresent(c -> {
            if (!status.equals(c.getStatus()) && ("ACTIVE".equals(c.getStatus()) || HANDED_OVER.equals(c.getStatus()))) {
                c.setStatus(status);
                conversationRepository.save(c);
            }
        });
    }

    /** A transcript message: the relayed user turn or a human-agent message. */
    void saveMessage(UUID conversationId, String role, String content, ObjectNode metadata) {
        messageRepository.save(ConversationMessageEntity.builder()
                .conversationId(conversationId)
                .role(role)
                .content(content)
                .metadata(metadata)
                .createdAt(Instant.now())
                .build());
    }

    /** A service notice (connect / joined / ended message) in the transcript. */
    void saveNotice(UUID conversationId, String message, ConversationHandoffEntity handoff, JsonNode agent) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.putObject("handoff").put("id", handoff.getId().toString());
        if (agent != null) {
            metadata.set("humanAgent", agent);
        }
        saveMessage(conversationId, ROLE_NOTICE, message, metadata);
    }

    void recordEvent(ConversationHandoffEntity handoff, String kind, Map<String, Object> detail) {
        handoffEventRepository.save(ConversationHandoffEventEntity.builder()
                .handoffId(handoff.getId())
                .conversationId(handoff.getConversationId())
                .kind(kind)
                .detail(objectMapper.valueToTree(detail))
                .createdAt(Instant.now())
                .build());
    }

    /** Live bus; a failing publisher never fails the handoff. */
    void publish(UUID conversationId, String kind, List<Map<String, Object>> traces, Map<String, Object> data) {
        try {
            publisher.publish(new HandoffLiveEvent(conversationId, kind, traces, data, Instant.now()));
        } catch (RuntimeException e) {
            log.warn("Handoff live event publish failed: {}", e.toString());
        }
    }

    JsonNode agentJson(ConversationHandoffEntity handoff) {
        return objectMapper.valueToTree(agentMap(handoff));
    }

    ArrayNode attachmentsJson(List<RuntimeFileRef> files) {
        ArrayNode array = objectMapper.createArrayNode();
        for (RuntimeFileRef file : files) {
            array.add(objectMapper.valueToTree(fileMap(file)));
        }
        return array;
    }
}
