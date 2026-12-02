package com.platform.application.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.lifecycle.TranscriptLifecycleEvent;
import com.platform.application.runtime.RuntimeFileRef;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationHandoffEntity;
import com.platform.persistence.jpa.repository.ConversationHandoffRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.platform.application.handoff.HandoffSupport.agentMap;
import static com.platform.application.handoff.HandoffSupport.agentName;
import static com.platform.application.handoff.HandoffSupport.fileMap;
import static com.platform.application.handoff.HandoffSupport.firstNonBlank;
import static com.platform.application.handoff.HandoffSupport.textOrNull;
import static com.platform.application.handoff.HandoffSupport.textTrace;
import static com.platform.application.handoff.HandoffSupport.trace;
import static com.platform.application.handoff.HandoffSupport.truncate;
import static com.platform.application.handoff.HandoffSupport.voiceflowAgent;
import static com.platform.application.handoff.HumanHandoffService.ROLE_HUMAN_AGENT;

/**
 * State changes of a live handoff after it was requested: the human agent joining, their
 * messages and files ({@link HandoffInboundWebhookService} applies these from the inbound webhook),
 * and the end, whoever ends it ({@link #markEnded}). Each one persists, records a timeline event,
 * delivers the matching platform webhook and publishes on the live bus; it returns the Voiceflow
 * traces it published. No outbound calls to the handoff service happen here.
 */
@Component
public class HandoffTransitions {

    private static final Logger log = LoggerFactory.getLogger(HandoffTransitions.class);

    static final String RESUMED_MESSAGE = "You're back with the AI assistant.";

    private final HandoffRecorder recorder;
    private final ConversationHandoffRepository handoffRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final WebhookDeliveryService webhookDeliveryService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    /** Lifecycle events (functions' {@code handoff.ended} trigger). Absent → not published. */
    private final ObjectProvider<ApplicationEventPublisher> applicationEvents;

    public HandoffTransitions(HandoffRecorder recorder, ConversationHandoffRepository handoffRepository,
                              EnvironmentRepository environmentRepository, ProjectRepository projectRepository,
                              WebhookDeliveryService webhookDeliveryService, AuditService auditService,
                              ObjectMapper objectMapper, ObjectProvider<ApplicationEventPublisher> applicationEvents) {
        this.recorder = recorder;
        this.handoffRepository = handoffRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.webhookDeliveryService = webhookDeliveryService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.applicationEvents = applicationEvents;
    }

    // ---------------------------------------------------------------------------------------------
    // End
    // ---------------------------------------------------------------------------------------------

    /**
     * Ends a live handoff: ENDED, conversation back to ACTIVE (the AI answers again), a timeline
     * marker, the {@code conversation.handoff.ended} webhook and a live event. Returns its traces.
     */
    List<Map<String, Object>> markEnded(ConversationHandoffEntity handoff, String reason, String message) {
        handoff.setStatus("ENDED");
        handoff.setEndReason(truncate(reason, 64));
        handoff.setEndedAt(Instant.now());
        handoffRepository.save(handoff);
        recorder.setConversationStatus(handoff.getConversationId(), "ACTIVE");
        if (message != null && !message.isBlank()) {
            recorder.saveNotice(handoff.getConversationId(), message, handoff, recorder.agentJson(handoff));
        }
        recorder.recordEvent(handoff, "ended", Map.of("reason", String.valueOf(reason)));

        ConversationEntity conversation = recorder.conversation(handoff.getConversationId());
        environmentRepository.findById(conversation.getEnvironmentId()).ifPresent(environment -> {
            projectRepository.findById(environment.getProjectId()).ifPresent(project ->
                    auditService.record(ActorType.SYSTEM, "handoff", "conversation.handoff.end", "conversation",
                            conversation.getId(), null, objectMapper.valueToTree(Map.of("handoffId", handoff.getId().toString(),
                                    "reason", String.valueOf(reason))), null, null,
                            project.getOrganizationId(), project.getId(), environment.getId()));
            webhookDeliveryService.deliver(environment.getId(), environment.getBranchName(),
                    WebhookEventType.CONVERSATION_HANDOFF_ENDED,
                    Map.of("handoffId", handoff.getId().toString(), "reason", String.valueOf(reason)),
                    conversation.getId(), conversation.getAgentId());
        });

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "chat_ended");
        payload.put("conversationID", handoff.getExternalConversationId());
        payload.put("message", message != null && !message.isBlank() ? message : RESUMED_MESSAGE);
        payload.put("reason", reason);
        List<Map<String, Object>> traces = List.of(trace("live-agent-handoff", payload));
        recorder.publish(handoff.getConversationId(), "ended", traces,
                Map.of("handoffId", handoff.getId().toString(), "status", "ENDED"));
        ApplicationEventPublisher events = applicationEvents.getIfAvailable();
        if (events != null) {
            try {
                events.publishEvent(new TranscriptLifecycleEvent(conversation.getId(), conversation.getEnvironmentId(),
                        TranscriptLifecycleEvent.HANDOFF_ENDED, reason));
            } catch (RuntimeException e) {
                log.warn("Handoff-ended lifecycle listeners failed for conversation {}", conversation.getId(), e);
            }
        }
        return traces;
    }

    // ---------------------------------------------------------------------------------------------
    // Inbound effects (called by HandoffInboundWebhookService)
    // ---------------------------------------------------------------------------------------------

    /** {@code agent.joined}: ACTIVE + agent info. Returns traces published. */
    List<Map<String, Object>> agentJoined(ConversationHandoffEntity handoff, JsonNode agent, String message) {
        boolean wasActive = "ACTIVE".equals(handoff.getStatus());
        applyAgent(handoff, agent);
        handoff.setStatus("ACTIVE");
        if (handoff.getStartedAt() == null) {
            handoff.setStartedAt(Instant.now());
        }
        handoffRepository.save(handoff);
        if (message != null && !message.isBlank()) {
            recorder.saveNotice(handoff.getConversationId(), message, handoff, recorder.agentJson(handoff));
        }
        recorder.recordEvent(handoff, "started", Map.of("agent", agentMap(handoff)));
        if (!wasActive) {
            deliverStarted(handoff);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "participant_joined");
        payload.put("conversationID", handoff.getExternalConversationId());
        payload.put("message", message != null && !message.isBlank() ? message : agentName(handoff) + " joined the conversation.");
        payload.put("agent", voiceflowAgent(handoff));
        List<Map<String, Object>> traces = List.of(trace("live-agent-handoff", payload));
        recorder.publish(handoff.getConversationId(), "started", traces, Map.of("handoffId", handoff.getId().toString(),
                "status", "ACTIVE", "agent", agentMap(handoff)));
        return traces;
    }

    /** {@code message.received}: a human-agent transcript message. */
    List<Map<String, Object>> agentMessage(ConversationHandoffEntity handoff, JsonNode agent, String text) {
        ensureActive(handoff, agent);
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.set("humanAgent", recorder.agentJson(handoff));
        metadata.putObject("handoff").put("id", handoff.getId().toString());
        recorder.saveMessage(handoff.getConversationId(), ROLE_HUMAN_AGENT, text, metadata);
        deliverAgentMessage(handoff, text, null);
        List<Map<String, Object>> traces = List.of(textTrace(text, Map.of("humanAgent", agentMap(handoff))));
        recorder.publish(handoff.getConversationId(), "message", traces, Map.of("handoffId", handoff.getId().toString(),
                "agent", agentMap(handoff), "text", text));
        return traces;
    }

    /** {@code file.received}: a human-agent message with one attachment; {@code visual} trace for images. */
    List<Map<String, Object>> agentFile(ConversationHandoffEntity handoff, JsonNode agent, RuntimeFileRef file, String text) {
        ensureActive(handoff, agent);
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.set("humanAgent", recorder.agentJson(handoff));
        metadata.putObject("handoff").put("id", handoff.getId().toString());
        metadata.set("attachments", recorder.attachmentsJson(List.of(file)));
        String label = text != null && !text.isBlank() ? text
                : "Sent a file" + (file.filename() != null ? ": " + file.filename() : "");
        recorder.saveMessage(handoff.getConversationId(), ROLE_HUMAN_AGENT, label, metadata);
        deliverAgentMessage(handoff, label, file);
        List<Map<String, Object>> traces = fileTraces(handoff, file, text);
        recorder.publish(handoff.getConversationId(), "file", traces, Map.of("handoffId", handoff.getId().toString(),
                "agent", agentMap(handoff), "file", fileMap(file)));
        return traces;
    }

    /**
     * Trace mapping for an agent file: an image MIME type is a Voiceflow {@code visual} trace
     * ({@code {visualType: "image", image: url, dimensions: null, canvasVisibility: "full", file, humanAgent}}),
     * preceded by a {@code text} trace when the event carried text; anything else is one {@code text}
     * trace {@code {message, file: {url, filename, mimeType, size}, humanAgent}}.
     */
    static List<Map<String, Object>> fileTraces(ConversationHandoffEntity handoff, RuntimeFileRef file, String text) {
        List<Map<String, Object>> traces = new ArrayList<>();
        boolean image = file.mimeType() != null && file.mimeType().toLowerCase().startsWith("image/");
        if (image) {
            if (text != null && !text.isBlank()) {
                traces.add(textTrace(text, Map.of("humanAgent", agentMap(handoff))));
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("visualType", "image");
            payload.put("image", file.url());
            payload.put("dimensions", null);
            payload.put("canvasVisibility", "full");
            payload.put("file", fileMap(file));
            payload.put("humanAgent", agentMap(handoff));
            traces.add(trace("visual", payload));
        } else {
            String message = text != null && !text.isBlank() ? text
                    : (file.filename() != null ? file.filename() : file.url());
            traces.add(textTrace(message, Map.of("file", fileMap(file), "humanAgent", agentMap(handoff))));
        }
        return traces;
    }

    /** {@code conversation.ended} from the service. */
    List<Map<String, Object>> serviceEnded(ConversationHandoffEntity handoff, String message) {
        return markEnded(handoff, "agent_ended", message);
    }

    private void ensureActive(ConversationHandoffEntity handoff, JsonNode agent) {
        boolean wasActive = "ACTIVE".equals(handoff.getStatus());
        applyAgent(handoff, agent);
        if (!wasActive) {
            handoff.setStatus("ACTIVE");
            if (handoff.getStartedAt() == null) {
                handoff.setStartedAt(Instant.now());
            }
        }
        handoffRepository.save(handoff);
        if (!wasActive) {
            recorder.recordEvent(handoff, "started", Map.of("agent", agentMap(handoff), "implicit", true));
            deliverStarted(handoff);
        }
    }

    private void deliverStarted(ConversationHandoffEntity handoff) {
        ConversationEntity conversation = recorder.conversation(handoff.getConversationId());
        environmentRepository.findById(conversation.getEnvironmentId()).ifPresent(environment ->
                webhookDeliveryService.deliver(environment.getId(), environment.getBranchName(),
                        WebhookEventType.CONVERSATION_HANDOFF_STARTED,
                        Map.of("handoffId", handoff.getId().toString(), "agent", agentMap(handoff)),
                        conversation.getId(), conversation.getAgentId()));
    }

    private void deliverAgentMessage(ConversationHandoffEntity handoff, String text, RuntimeFileRef file) {
        ConversationEntity conversation = recorder.conversation(handoff.getConversationId());
        environmentRepository.findById(conversation.getEnvironmentId()).ifPresent(environment -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("role", ROLE_HUMAN_AGENT);
            data.put("content", text);
            data.put("agent", agentMap(handoff));
            if (file != null) {
                data.put("file", fileMap(file));
            }
            webhookDeliveryService.deliver(environment.getId(), environment.getBranchName(), WebhookEventType.MESSAGE_SENT,
                    data, conversation.getId(), conversation.getAgentId());
        });
    }

    private static void applyAgent(ConversationHandoffEntity handoff, JsonNode agent) {
        if (agent == null || !agent.isObject()) {
            return;
        }
        String name = textOrNull(agent.get("name"));
        if (name != null) {
            handoff.setAgentName(truncate(name, 255));
        }
        String id = textOrNull(agent.get("id"));
        if (id != null) {
            handoff.setAgentExternalId(truncate(id, 255));
        }
        String avatar = firstNonBlank(textOrNull(agent.get("avatarUrl")), textOrNull(agent.get("imageUrl")));
        if (avatar != null && avatar.matches("(?i)^https?://.*")) {
            handoff.setAgentAvatarUrl(truncate(avatar, 2048));
        }
    }
}
