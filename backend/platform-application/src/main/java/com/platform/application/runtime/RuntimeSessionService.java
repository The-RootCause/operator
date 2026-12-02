package com.platform.application.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.chat.ChatExecutionService;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.clock.ReservedClockKeys;
import com.platform.application.config.RuntimeProperties;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.state.StateShapeObservationService;
import com.platform.application.traffic.TrafficSplitResolver;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.RuntimeSessionEntity;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.RuntimeFileRepository;
import com.platform.persistence.jpa.repository.RuntimeSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The V4 session model ({@code runtime_sessions}): create (by environment id/alias or through the
 * traffic split), authenticate a {@code sessionKey}, sliding expiry, and ending (explicit
 * {@code end} action, {@code replaced} by a newer session for the same user + environment, or
 * {@code timeout} via {@link RuntimeSessionSweeper}). Every end is an atomic conditional
 * {@code UPDATE ... WHERE ended_at IS NULL}, so with several backend instances exactly one of
 * them performs the side effects (conversation {@code ENDED}, files expired,
 * {@code runtime.session.end} + {@code conversation.ended} webhooks).
 */
@Service
public class RuntimeSessionService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeSessionService.class);
    static final int MAX_USER_ID_LENGTH = 256;

    public static final String END_REASON_END = "end";
    public static final String END_REASON_REPLACED = "replaced";
    public static final String END_REASON_TIMEOUT = "timeout";

    /** Result of {@link #create}: the raw key is returned exactly once. */
    public record CreatedSession(String sessionKey, UUID transcriptId, String versionId, UUID sessionId, UUID environmentId) {
    }

    /** Result of {@link #authenticate}. */
    public sealed interface AuthResult {
        record Ok(RuntimeSessionPrincipal principal) implements AuthResult {
        }

        /** Not a session key at all (missing, wrong format) → 401. */
        record Malformed() implements AuthResult {
        }

        /** Well-formed but unknown, ended or expired → 404. */
        record NotFound() implements AuthResult {
        }
    }

    private final RuntimeSessionRepository sessions;
    private final RuntimeFileRepository files;
    private final EnvironmentRepository environments;
    private final ConversationRepository conversations;
    private final ChatExecutionService chatExecutionService;
    private final ConversationStateService conversationStateService;
    private final StateShapeObservationService shapeObservations;
    private final TrafficSplitResolver trafficSplitResolver;
    private final GitChangeProposalService gitChangeProposalService;
    private final EnvironmentVersionResolver versionResolver;
    private final WebhookDeliveryService webhooks;
    private final Duration ttl;
    private final Duration inactivityTimeout;
    private final ApplicationEventPublisher events;

    public RuntimeSessionService(
            RuntimeSessionRepository sessions, RuntimeFileRepository files, EnvironmentRepository environments,
            ConversationRepository conversations, ChatExecutionService chatExecutionService,
            ConversationStateService conversationStateService, StateShapeObservationService shapeObservations,
            TrafficSplitResolver trafficSplitResolver, GitChangeProposalService gitChangeProposalService,
            EnvironmentVersionResolver versionResolver, WebhookDeliveryService webhooks,
            ApplicationEventPublisher events,
            RuntimeProperties properties) {
        this.sessions = sessions;
        this.files = files;
        this.environments = environments;
        this.conversations = conversations;
        this.chatExecutionService = chatExecutionService;
        this.conversationStateService = conversationStateService;
        this.shapeObservations = shapeObservations;
        this.trafficSplitResolver = trafficSplitResolver;
        this.gitChangeProposalService = gitChangeProposalService;
        this.versionResolver = versionResolver;
        this.webhooks = webhooks;
        this.ttl = properties.session().ttl();
        this.inactivityTimeout = properties.session().inactivityTimeout();
        this.events = events;
    }

    // ---------------------------------------------------------------------------------------------
    // Create

    /**
     * {@code POST /v4/sessions/{projectID}[/environments/{environmentID}]}.
     *
     * @param keyProjectId   the authenticated runtime API key's project
     * @param pathProjectId  {@code projectID} from the path; must equal the key's project, else 404
     * @param environmentRef env UUID or alias (name or branch, case-insensitive); {@code null} = the
     *                       project's default environment routed through the traffic split
     */
    public CreatedSession create(UUID keyProjectId, String pathProjectId, String environmentRef,
                                 String userId, JsonNode variables) {
        if (!keyProjectId.toString().equalsIgnoreCase(pathProjectId == null ? "" : pathProjectId.trim())) {
            throw new RuntimeApiException(404, "project_not_found", "Project not found: " + pathProjectId);
        }
        if (userId == null || userId.isBlank()) {
            throw RuntimeApiException.badRequest("userID", "userID is required.");
        }
        if (userId.length() > MAX_USER_ID_LENGTH) {
            throw RuntimeApiException.badRequest("userID", "userID must be at most " + MAX_USER_ID_LENGTH + " characters.");
        }
        UUID requestedEnvironmentId;
        UUID environmentId;
        if (environmentRef == null) {
            EnvironmentEntity source = environments.findByProjectId(keyProjectId).stream()
                    .filter(EnvironmentEntity::isDefault)
                    .findFirst()
                    .orElseThrow(() -> new RuntimeApiException(404, "environment_not_found",
                            "This project has no default environment; use /v4/sessions/{projectID}/environments/{environmentID}."));
            requestedEnvironmentId = source.getId();
            environmentId = trafficSplitResolver.resolveEnvironment(source.getId(), userId);
        } else {
            environmentId = resolveEnvironment(keyProjectId, environmentRef).getId();
            requestedEnvironmentId = null;
        }
        // Session creation always creates the conversation, so the reserved replay-clock keys
        // (__clock_override/__clock_frozen) are honoured here and stripped from the state.
        ReservedClockKeys.Extracted reserved =
                ReservedClockKeys.extract(variables, "variables");
        Map<String, JsonNode> validated = conversationStateService.validate(environmentId, reserved.variables(), "variables");
        EnvironmentEntity environment = environments.findById(environmentId)
                .orElseThrow(() -> new RuntimeApiException(404, "environment_not_found", "Environment not found."));
        UUID agentId = environment.getMainAgentId() != null
                ? environment.getMainAgentId()
                : gitChangeProposalService.getOrCreateMainAgent(environmentId, "runtime:" + userId);
        String versionId = versionResolver.versionId(environmentId);

        endLiveSessionsOf(keyProjectId, environmentId, userId);
        UUID conversationId = reserved.pin() == null
                ? chatExecutionService.startConversation(agentId, userId, validated)
                : chatExecutionService.startConversation(agentId, userId, validated, reserved.pin());
        shapeObservations.observe(environmentId, validated, StateShapeObservationService.Source.V4);

        String key = RuntimeSessionKeys.newKey();
        RuntimeSessionEntity saved;
        try {
            saved = sessions.saveAndFlush(newSession(keyProjectId, environmentId, requestedEnvironmentId, conversationId,
                    userId, key, versionId));
        } catch (DataIntegrityViolationException raced) {
            // A concurrent create for the same user + environment won the unique live-session slot:
            // the newest request wins, so end that one and insert again.
            endLiveSessionsOf(keyProjectId, environmentId, userId);
            saved = sessions.saveAndFlush(newSession(keyProjectId, environmentId, requestedEnvironmentId, conversationId,
                    userId, key, versionId));
        }
        webhooks.deliverRuntimeEvent(environmentId, WebhookEventType.RUNTIME_SESSION_START,
                lifecyclePayload(saved, environment, null));
        return new CreatedSession(key, conversationId, versionId, saved.getId(), environmentId);
    }

    private RuntimeSessionEntity newSession(UUID projectId, UUID environmentId, UUID requestedEnvironmentId,
                                            UUID conversationId, String userId, String key, String versionId) {
        Instant now = Instant.now();
        return RuntimeSessionEntity.builder()
                .projectId(projectId)
                .environmentId(environmentId)
                .requestedEnvironmentId(requestedEnvironmentId)
                .conversationId(conversationId)
                .userId(userId)
                .sessionKeyHash(RuntimeSessionKeys.sha256Hex(key))
                .keyPrefix(RuntimeSessionKeys.prefixOf(key))
                .createdAt(now)
                .lastActiveAt(now)
                .expiresAt(slidingExpiry(now, now))
                .launched(false)
                .versionId(versionId)
                .build();
    }

    /**
     * The environment a V4 client names ({@code environmentID}: UUID, or name/branch alias) within
     * {@code projectId}; 404 {@code environment_not_found} otherwise. Used by the Socket.IO server.
     */
    public UUID resolveEnvironmentId(UUID projectId, String environmentRef) {
        if (environmentRef == null || environmentRef.isBlank()) {
            throw RuntimeApiException.badRequest("environmentID", "environmentID is required.");
        }
        return resolveEnvironment(projectId, environmentRef).getId();
    }

    /** The environment's current {@code versionID} (see {@link EnvironmentVersionResolver}). */
    public String currentVersionId(UUID environmentId) {
        return versionResolver.versionId(environmentId);
    }

    /** env UUID, or name/branch (case-insensitive) within the project; anything else → 404. */
    EnvironmentEntity resolveEnvironment(UUID projectId, String ref) {
        String trimmed = ref.trim();
        List<EnvironmentEntity> candidates = environments.findByProjectId(projectId);
        try {
            UUID id = UUID.fromString(trimmed);
            Optional<EnvironmentEntity> byId = candidates.stream().filter(e -> e.getId().equals(id)).findFirst();
            if (byId.isPresent()) {
                return byId.get();
            }
        } catch (IllegalArgumentException notAUuid) {
            // fall through to alias matching
        }
        String alias = trimmed.toLowerCase(Locale.ROOT);
        return candidates.stream()
                .filter(e -> alias.equals(lower(e.getBranchName())))
                .findFirst()
                .or(() -> candidates.stream().filter(e -> alias.equals(lower(e.getName()))).findFirst())
                .orElseThrow(() -> new RuntimeApiException(404, "environment_not_found",
                        "Environment not found in this project: " + ref));
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    Instant slidingExpiry(Instant createdAt, Instant now) {
        Instant hardCap = createdAt.plus(ttl);
        Instant idle = now.plus(inactivityTimeout);
        return idle.isBefore(hardCap) ? idle : hardCap;
    }

    // ---------------------------------------------------------------------------------------------
    // Authenticate / touch

    public AuthResult authenticate(String presentedKey) {
        if (!RuntimeSessionKeys.isWellFormed(presentedKey)) {
            return new AuthResult.Malformed();
        }
        Optional<RuntimeSessionEntity> found = sessions.findBySessionKeyHash(RuntimeSessionKeys.sha256Hex(presentedKey));
        Instant now = Instant.now();
        if (found.isEmpty() || found.get().getEndedAt() != null || !found.get().getExpiresAt().isAfter(now)) {
            return new AuthResult.NotFound();
        }
        RuntimeSessionEntity s = found.get();
        return new AuthResult.Ok(new RuntimeSessionPrincipal(
                s.getId(), s.getProjectId(), s.getEnvironmentId(), s.getConversationId(), s.getUserId(), s.getKeyPrefix()));
    }

    /** Slides the session's expiry; 404 if it expired/ended in the meantime. */
    public RuntimeSessionEntity touch(UUID sessionId) {
        RuntimeSessionEntity session = sessions.findById(sessionId).orElseThrow(RuntimeApiException::sessionNotFound);
        Instant now = Instant.now();
        if (sessions.touch(sessionId, now, slidingExpiry(session.getCreatedAt(), now)) == 0) {
            throw RuntimeApiException.sessionNotFound();
        }
        return session;
    }

    /** {@link #touch} without exposing the entity (for {@code platform-api}, e.g. a socket resume). */
    public void keepAlive(UUID sessionId) {
        touch(sessionId);
    }

    /** {@code true} only for the first launch of a session. */
    public boolean markLaunched(UUID sessionId) {
        return sessions.markLaunched(sessionId) == 1;
    }

    public String versionIdOf(UUID sessionId) {
        return sessions.findById(sessionId).map(RuntimeSessionEntity::getVersionId).orElse(null);
    }

    // ---------------------------------------------------------------------------------------------
    // End

    /** Ends one session (explicit {@code end} action). {@code false} if it was already ended. */
    public boolean end(UUID sessionId, String reason) {
        String endReason = reason == null || reason.isBlank() ? END_REASON_END : truncate(reason, 200);
        if (sessions.endIfLive(sessionId, endReason, Instant.now()) == 0) {
            return false;
        }
        afterEnded(sessionId);
        return true;
    }

    private void endLiveSessionsOf(UUID projectId, UUID environmentId, String userId) {
        for (UUID ended : sessions.endLiveForUser(projectId, environmentId, userId, END_REASON_REPLACED, Instant.now())) {
            afterEnded(ended);
        }
    }

    /** Sweeper entry point: ends up to {@code limit} expired sessions. @return how many were ended here. */
    public int sweepExpired(int limit) {
        List<UUID> claimed = sessions.claimExpired(Instant.now(), limit);
        for (UUID id : claimed) {
            afterEnded(id);
        }
        return claimed.size();
    }

    /** Side effects for a session this instance just ended. Never throws. */
    private void afterEnded(UUID sessionId) {
        RuntimeSessionEntity session;
        try {
            session = sessions.findById(sessionId).orElse(null);
        } catch (RuntimeException e) {
            log.warn("Could not load ended runtime session {}", sessionId, e);
            return;
        }
        if (session == null) {
            return;
        }
        try {
            files.expireForSession(sessionId, Instant.now());
            ConversationEntity conversation = conversations.findById(session.getConversationId()).orElse(null);
            if (conversation != null && (conversation.getStatus() == null || "ACTIVE".equalsIgnoreCase(conversation.getStatus())
                    || "HANDED_OVER".equalsIgnoreCase(conversation.getStatus()))) {
                conversation.setStatus("ENDED");
                conversations.save(conversation);
            }
            EnvironmentEntity environment = environments.findById(session.getEnvironmentId()).orElse(null);
            webhooks.deliverRuntimeEvent(session.getEnvironmentId(), WebhookEventType.RUNTIME_SESSION_END,
                    lifecyclePayload(session, environment, session.getEndReason()));
            webhooks.deliver(session.getEnvironmentId(), environment == null ? null : environment.getBranchName(),
                    WebhookEventType.CONVERSATION_ENDED,
                    Map.of("principalId", session.getUserId(), "endReason", String.valueOf(session.getEndReason())),
                    // The conversation's root agent (the one it started with), like every other conversation.ended.
                    session.getConversationId(), conversation == null ? null : conversation.getAgentId());
        } catch (RuntimeException e) {
            log.warn("Post-end side effects failed for runtime session {}", sessionId, e);
        }
        try {
            events.publishEvent(new RuntimeSessionEndedEvent(sessionId, session.getConversationId(),
                    session.getEndReason() == null ? END_REASON_END : session.getEndReason()));
        } catch (RuntimeException e) {
            log.warn("Session-ended listeners failed for runtime session {}", sessionId, e);
        }
    }

    /** The Voiceflow lifecycle webhook {@code data}. */
    static Map<String, Object> lifecyclePayload(RuntimeSessionEntity session, EnvironmentEntity environment, String endReason) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionID", session.getId().toString());
        data.put("transcriptID", session.getConversationId().toString());
        data.put("environmentID", session.getEnvironmentId().toString());
        data.put("versionID", session.getVersionId());
        data.put("projectEnvironmentAlias", environment == null ? null : environment.getBranchName());
        data.put("userID", session.getUserId());
        if (endReason != null) {
            data.put("endReason", endReason);
        }
        return data;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
