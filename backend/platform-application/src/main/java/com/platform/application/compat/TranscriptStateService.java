package com.platform.application.compat;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.integration.ConflictException;
import com.platform.application.state.StateShapeObservationService;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Backs the Voiceflow-style, transcript-keyed runtime state API ({@code /state/transcript/{transcriptId}},
 * {@code platform-api}'s {@code RuntimeTranscriptStateController}). A transcript is one conversation:
 * {@code transcriptId} = {@code conversations.id}. Unlike Voiceflow's {@code /state/user/{userID}}
 * family, this addresses one conversation directly rather than "the user's current session".
 *
 * <p><b>Ownership</b>: the authenticating runtime key is project-scoped; the conversation's
 * environment must belong to that project. An unknown id, a malformed id and another project's
 * conversation are all the same 404 (no existence leak).
 *
 * <p><b>Validation and writes</b> reuse {@link ConversationStateService}: identical rules
 * (identifier keys, declared types, ≤ 100 keys / 64 KB, 400 with {@code field: "variables[.key]"})
 * and the same write path as a tool's {@code state.set} — one {@code STATE_UPDATE} timeline row per
 * changed key with {@code "actor": "runtime:<keyPrefix>"}, plus one {@code conversation.state.update}
 * audit row (actor {@code SYSTEM}/{@code runtime:<keyPrefix>}).
 *
 * <p><b>Ended conversations</b>: {@code conversations.status} is today always {@code ACTIVE} (the
 * column is reserved for a future ended/archived concept); reads work for any status, but writes to
 * a conversation whose status is anything other than {@code ACTIVE} are a 409
 * {@code CONVERSATION_ENDED}, so state can't be rewritten under a closed transcript once that
 * lifecycle exists. A turn in flight does not block writes (same as a mid-turn {@code state.set}).
 */
@Service
public class TranscriptStateService {

    /** The Voiceflow-shaped state object: {@code {transcriptId, variables, updatedAt}}. */
    public record TranscriptState(String transcriptId, JsonNode variables, Instant updatedAt) {
    }

    private final ConversationRepository conversationRepository;
    private final EnvironmentRepository environmentRepository;
    private final ConversationStateRepository conversationStateRepository;
    private final AgentExecutionTraceRepository agentExecutionTraceRepository;
    private final ConversationStateService conversationStateService;
    private final StateShapeObservationService shapeObservations;

    public TranscriptStateService(
            ConversationRepository conversationRepository,
            EnvironmentRepository environmentRepository,
            ConversationStateRepository conversationStateRepository,
            AgentExecutionTraceRepository agentExecutionTraceRepository,
            ConversationStateService conversationStateService,
            StateShapeObservationService shapeObservations) {
        this.conversationRepository = conversationRepository;
        this.environmentRepository = environmentRepository;
        this.conversationStateRepository = conversationStateRepository;
        this.agentExecutionTraceRepository = agentExecutionTraceRepository;
        this.conversationStateService = conversationStateService;
        this.shapeObservations = shapeObservations;
    }

    public TranscriptState get(UUID projectId, String transcriptId) {
        ConversationEntity conversation = requireOwned(projectId, transcriptId);
        return snapshot(conversation);
    }

    /**
     * {@code PUT}: the state becomes exactly {@code variables} (a {@code null} value = absent);
     * every other key is removed.
     */
    public TranscriptState replace(UUID projectId, String transcriptId, JsonNode variables, String actor) {
        ConversationEntity conversation = requireWritable(projectId, transcriptId);
        if (variables == null || variables.isNull() || variables.isMissingNode()) {
            throw new InvalidFieldException("variables", "variables is required: a JSON object of {key: value}.");
        }
        Map<String, JsonNode> validated =
                conversationStateService.validate(conversation.getEnvironmentId(), variables, "variables");
        Map<String, JsonNode> entries = new LinkedHashMap<>(validated);
        conversationStateService.getState(conversation.getId()).keySet().stream()
                .filter(key -> !validated.containsKey(key))
                .forEach(key -> entries.put(key, null));
        conversationStateService.merge(conversation.getId(), entries, ActorType.SYSTEM, actor);
        shapeObservations.observe(conversation.getEnvironmentId(), validated, StateShapeObservationService.Source.TRANSCRIPT);
        return snapshot(conversation);
    }

    /** {@code PATCH .../variables}: merge (set/overwrite, {@code null} removes, others untouched). */
    public TranscriptState patchVariables(UUID projectId, String transcriptId, JsonNode variables, String actor) {
        ConversationEntity conversation = requireWritable(projectId, transcriptId);
        if (variables == null || variables.isNull() || variables.isMissingNode()) {
            throw new InvalidFieldException("variables", "Body is required: a JSON object of {key: value}.");
        }
        Map<String, JsonNode> validated =
                conversationStateService.validate(conversation.getEnvironmentId(), variables, "variables");
        conversationStateService.merge(conversation.getId(), validated, ActorType.SYSTEM, actor);
        shapeObservations.observe(conversation.getEnvironmentId(), validated, StateShapeObservationService.Source.TRANSCRIPT);
        return snapshot(conversation);
    }

    /**
     * {@code DELETE}: resets the state to what a brand-new conversation in this environment starts
     * with — the declared defaults (keys without a default are absent), not an empty object — so
     * templates keep resolving declared values exactly as on turn one.
     */
    public TranscriptState reset(UUID projectId, String transcriptId, String actor) {
        ConversationEntity conversation = requireWritable(projectId, transcriptId);
        Map<String, JsonNode> defaults = conversationStateService.declaredDefaults(conversation.getEnvironmentId());
        Map<String, JsonNode> entries = new LinkedHashMap<>(defaults);
        conversationStateService.getState(conversation.getId()).keySet().stream()
                .filter(key -> !defaults.containsKey(key))
                .forEach(key -> entries.put(key, null));
        conversationStateService.merge(conversation.getId(), entries, ActorType.SYSTEM, actor);
        return snapshot(conversation);
    }

    private ConversationEntity requireWritable(UUID projectId, String transcriptId) {
        ConversationEntity conversation = requireOwned(projectId, transcriptId);
        String status = conversation.getStatus();
        // HANDED_OVER (live human handoff) is still a running conversation.
        if (status != null && !"ACTIVE".equalsIgnoreCase(status) && !"HANDED_OVER".equalsIgnoreCase(status)) {
            throw new ConflictException("CONVERSATION_ENDED",
                    "Transcript " + transcriptId + " is " + status.toLowerCase() + "; its state can no longer be changed.",
                    null);
        }
        return conversation;
    }

    private ConversationEntity requireOwned(UUID projectId, String transcriptId) {
        UUID id;
        try {
            id = UUID.fromString(transcriptId);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw notFound(transcriptId);
        }
        return conversationRepository.findById(id)
                .filter(conversation -> environmentRepository.findById(conversation.getEnvironmentId())
                        .map(EnvironmentEntity::getProjectId)
                        .filter(projectId::equals)
                        .isPresent())
                .orElseThrow(() -> notFound(transcriptId));
    }

    private static NoSuchElementException notFound(String transcriptId) {
        return new NoSuchElementException("Transcript not found: " + transcriptId);
    }

    /** {@code updatedAt} = the latest state write (row or STATE_UPDATE trace), else the conversation's creation. */
    private TranscriptState snapshot(ConversationEntity conversation) {
        UUID id = conversation.getId();
        Map<String, JsonNode> state = conversationStateService.getState(id);
        Optional<Instant> latestRow = conversationStateRepository.findById_ConversationId(id).stream()
                .map(ConversationStateEntity::getUpdatedAt)
                .filter(Objects::nonNull)
                .max(Instant::compareTo);
        Optional<Instant> latestTrace = agentExecutionTraceRepository
                .findTopByConversationIdAndSpanTypeOrderByStartedAtDesc(id, SpanType.STATE_UPDATE)
                .map(AgentExecutionTraceEntity::getStartedAt);
        Instant updatedAt = Stream.of(latestRow, latestTrace, Optional.ofNullable(conversation.getCreatedAt()))
                .flatMap(Optional::stream)
                .max(Instant::compareTo)
                .orElse(null);
        return new TranscriptState(id.toString(), conversationStateService.toJson(state), updatedAt);
    }
}
