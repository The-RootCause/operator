package com.platform.application.lifecycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.handoff.HumanHandoffService;
import com.platform.application.runtime.RuntimeSessionService;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.RuntimeSessionEntity;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.RuntimeSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * {@code POST /api/v1/conversations/{id}/end}: closes a conversation (status {@code ENDED}).
 * <ul>
 *   <li>A live human handoff is ended first (the user is "back with the AI", firing
 *       {@code handoff.ended}), then the conversation.</li>
 *   <li>A live V4 runtime session on the conversation is ended through
 *       {@link RuntimeSessionService#end} — the same side effects as the V4 {@code end} action
 *       (status, files, {@code runtime.session.end} + {@code conversation.ended} webhooks, Socket.IO
 *       {@code session.ended}, and {@code transcript.ended} via {@link TranscriptLifecycleBridge}).</li>
 *   <li>Otherwise the status is set here, {@code conversation.ended} delivered and
 *       {@link TranscriptLifecycleEvent#TRANSCRIPT_ENDED} published.</li>
 * </ul>
 * An already-ended conversation is a no-op (idempotent, no second event). An ended conversation
 * takes no new chat turns (the native chat answers with an error event; the Voiceflow V3 runtime
 * starts a fresh transcript for the user); reads and runs on it keep working.
 */
@Service
public class ConversationLifecycleService {

    private static final Logger log = LoggerFactory.getLogger(ConversationLifecycleService.class);

    public record EndResult(UUID conversationId, String status, boolean alreadyEnded) {
    }

    private final ConversationRepository conversations;
    private final EnvironmentRepository environments;
    private final ProjectRepository projects;
    private final RuntimeSessionRepository runtimeSessions;
    private final ObjectProvider<RuntimeSessionService> runtimeSessionService;
    private final ObjectProvider<HumanHandoffService> handoffService;
    private final WebhookDeliveryService webhooks;
    private final AuditService auditService;
    private final ApplicationEventPublisher events;
    private final ObjectMapper objectMapper;

    public ConversationLifecycleService(ConversationRepository conversations, EnvironmentRepository environments,
                                        ProjectRepository projects, RuntimeSessionRepository runtimeSessions,
                                        ObjectProvider<RuntimeSessionService> runtimeSessionService,
                                        ObjectProvider<HumanHandoffService> handoffService,
                                        WebhookDeliveryService webhooks, AuditService auditService,
                                        ApplicationEventPublisher events, ObjectMapper objectMapper) {
        this.conversations = conversations;
        this.environments = environments;
        this.projects = projects;
        this.runtimeSessions = runtimeSessions;
        this.runtimeSessionService = runtimeSessionService;
        this.handoffService = handoffService;
        this.webhooks = webhooks;
        this.auditService = auditService;
        this.events = events;
        this.objectMapper = objectMapper;
    }

    public EndResult end(UUID conversationId, String reason, String actorId) {
        ConversationEntity conversation = conversations.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found: " + conversationId));
        if ("ENDED".equalsIgnoreCase(conversation.getStatus())) {
            return new EndResult(conversationId, "ENDED", true);
        }
        String endReason = reason == null || reason.isBlank() ? "end" : reason.trim();
        if (endReason.length() > 200) {
            endReason = endReason.substring(0, 200);
        }
        HumanHandoffService handoff = handoffService.getIfAvailable();
        if (handoff != null && handoff.isHandedOver(conversationId)) {
            try {
                handoff.returnToAi(conversationId);
            } catch (RuntimeException e) {
                log.warn("Could not end the live handoff of conversation {} before ending it", conversationId, e);
            }
        }
        audit(conversation, actorId, endReason);

        RuntimeSessionService sessions = runtimeSessionService.getIfAvailable();
        List<RuntimeSessionEntity> live = runtimeSessions.findByConversationId(conversationId).stream()
                .filter(s -> s.getEndedAt() == null).toList();
        boolean endedViaSession = false;
        if (sessions != null) {
            for (RuntimeSessionEntity session : live) {
                endedViaSession |= sessions.end(session.getId(), endReason);
            }
        }
        if (!endedViaSession) {
            ConversationEntity fresh = conversations.findById(conversationId).orElse(conversation);
            fresh.setStatus("ENDED");
            conversations.save(fresh);
            EnvironmentEntity environment = environments.findById(fresh.getEnvironmentId()).orElse(null);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("principalId", fresh.getPrincipalId());
            data.put("endReason", endReason);
            webhooks.deliver(fresh.getEnvironmentId(), environment == null ? null : environment.getBranchName(),
                    WebhookEventType.CONVERSATION_ENDED, data, fresh.getId(), fresh.getAgentId());
            try {
                events.publishEvent(new TranscriptLifecycleEvent(fresh.getId(), fresh.getEnvironmentId(),
                        TranscriptLifecycleEvent.TRANSCRIPT_ENDED, endReason));
            } catch (RuntimeException e) {
                log.warn("Transcript-ended listeners failed for conversation {}", conversationId, e);
            }
        }
        return new EndResult(conversationId, "ENDED", false);
    }

    private void audit(ConversationEntity conversation, String actorId, String reason) {
        environments.findById(conversation.getEnvironmentId()).ifPresent(environment ->
                projects.findById(environment.getProjectId()).ifPresent(project ->
                        auditService.record(ActorType.USER, actorId, "conversation.end", "conversation", conversation.getId(),
                                null, objectMapper.valueToTree(Map.of("reason", reason)), null, null,
                                project.getOrganizationId(), project.getId(), environment.getId())));
    }
}
