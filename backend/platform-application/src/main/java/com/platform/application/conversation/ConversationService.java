package com.platform.application.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationHandoffEventEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationHandoffEventRepository;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Read-side service for the conversation debug/transcript viewer: a list of a given agent's past
 * conversations, and a full chronological timeline for one of them, aggregating
 * {@code conversation_messages} and {@code agent_execution_traces} into one ordered
 * {@link TimelineEvent} array — see that interface's javadoc for the exact event vocabulary,
 * including {@code conversation_init}/{@code state_update} (both now real, persisted trace rows,
 * not synthesized).
 */
@Service
public class ConversationService {

    private static final String DELEGATION_TOOL_PREFIX = "delegate_to_";
    private static final int PREVIEW_MAX_LENGTH = 160;

    private final ConversationRepository conversationRepository;
    private final ConversationMessageRepository conversationMessageRepository;
    private final AgentExecutionTraceRepository agentExecutionTraceRepository;
    private final ConversationStateRepository conversationStateRepository;
    private final AgentRepository agentRepository;
    private final ObjectMapper objectMapper;

    /** Human-handoff timeline markers. See HumanHandoffService. */
    private final ConversationHandoffEventRepository handoffEventRepository;

    public ConversationService(
            ConversationRepository conversationRepository,
            ConversationMessageRepository conversationMessageRepository,
            AgentExecutionTraceRepository agentExecutionTraceRepository,
            ConversationStateRepository conversationStateRepository,
            AgentRepository agentRepository,
            ObjectMapper objectMapper,
            ConversationHandoffEventRepository handoffEventRepository) {
        this.handoffEventRepository = handoffEventRepository;
        this.conversationRepository = conversationRepository;
        this.conversationMessageRepository = conversationMessageRepository;
        this.agentExecutionTraceRepository = agentExecutionTraceRepository;
        this.conversationStateRepository = conversationStateRepository;
        this.agentRepository = agentRepository;
        this.objectMapper = objectMapper;
    }

    public record ConversationSummary(
            UUID id,
            UUID agentId,
            String agentSlug,
            String agentName,
            String principalId,
            String status,
            /** {@link com.platform.persistence.jpa.entity.ConversationTurnState}'s name — see that enum's javadoc for the five-state machine. */
            String currentState,
            Instant createdAt,
            int messageCount,
            Instant lastActivityAt,
            String lastMessagePreview,
            List<String> toolsUsed,
            List<String> delegatedAgentSlugs,
            /** Generic scaffold for a future non-participating writer (e.g. an intent classifier) — see {@code V1__init.sql}. */
            JsonNode metadata
    ) {
    }

    public record ConversationTimeline(
            UUID conversationId,
            UUID agentId,
            String agentSlug,
            String agentName,
            UUID environmentId,
            String principalId,
            String status,
            String currentState,
            Instant createdAt,
            List<TimelineEvent> events,
            JsonNode metadata,
            /** Transferred-to agents, bottom first ({@code conversations.active_agent_stack}); null = root active. */
            JsonNode activeAgentStack
    ) {
    }

    /** All filters optional — {@code null} means "don't filter on this dimension". */
    public record Filter(UUID agentId, String toolName, String subagentSlug, Instant from, Instant to) {

        public static Filter empty() {
            return new Filter(null, null, null, null, null);
        }
    }

    public static final int DEFAULT_LIMIT = 200;

    /**
     * Most-recent-first list of an environment's conversations — across every agent in it, not just
     * one — optionally filtered by root agent, a directly-called tool name, a delegated subagent
     * slug, and/or a creation-time range. Mirrors {@link ToolCallHistoryQueryService#list}'s exact
     * shape/tradeoffs, including its one remaining inherited gap:
     *
     * <p><b>In-memory scan, no per-row environment index</b>: {@code agent_execution_traces} has no
     * {@code environment_id} column of its own, so this resolves the environment's conversation ids
     * first, then loads every matching {@code TOOL_CALL}/{@code DELEGATION} trace across all of them
     * and filters in memory — adequate for a self-hosted instance's real conversation counts; see
     * {@link ToolCallHistoryQueryService}'s class javadoc for the fuller rationale and the dedicated-
     * indexed-column fix if that ever stops being true.
     *
     * <p>{@code toolsUsed}/the {@code toolName} filter now DO include a delegated subagent's own
     * direct tool calls, not just the root agent's — {@code TraceRecorderPort} (see that interface's
     * javadoc and {@link ToolCallHistoryQueryService}'s updated class javadoc) closed the gap where
     * those never produced a {@code TOOL_CALL} row at all.
     */
    public List<ConversationSummary> listByEnvironment(UUID environmentId, Filter filter, int limit) {
        Filter f = filter != null ? filter : Filter.empty();
        List<ConversationEntity> conversations = conversationRepository.findByEnvironmentId(environmentId).stream()
                .filter(c -> f.agentId() == null || f.agentId().equals(c.getAgentId()))
                .filter(c -> f.from() == null || !c.getCreatedAt().isBefore(f.from()))
                .filter(c -> f.to() == null || !c.getCreatedAt().isAfter(f.to()))
                .toList();
        if (conversations.isEmpty()) {
            return List.of();
        }
        List<UUID> conversationIds = conversations.stream().map(ConversationEntity::getId).toList();

        Map<UUID, Set<String>> toolsByConversation = agentExecutionTraceRepository
                .findByConversationIdInAndSpanTypeOrderByStartedAtDesc(conversationIds, SpanType.TOOL_CALL).stream()
                .collect(Collectors.groupingBy(
                        AgentExecutionTraceEntity::getConversationId,
                        Collectors.mapping(t -> TraceJsonFields.textField(t.getInput(), "name"), Collectors.toSet())));

        Map<UUID, Set<String>> subagentsByConversation = agentExecutionTraceRepository
                .findByConversationIdInAndSpanTypeOrderByStartedAtDesc(conversationIds, SpanType.DELEGATION).stream()
                .collect(Collectors.groupingBy(
                        AgentExecutionTraceEntity::getConversationId,
                        Collectors.mapping(t -> childSlug(TraceJsonFields.textField(t.getInput(), "name")), Collectors.toSet())));

        Map<UUID, AgentEntity> agentsById = agentRepository
                .findAllById(conversations.stream().map(ConversationEntity::getAgentId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(AgentEntity::getId, a -> a));

        return conversations.stream()
                .filter(c -> f.toolName() == null
                        || toolsByConversation.getOrDefault(c.getId(), Set.of()).contains(f.toolName()))
                .filter(c -> f.subagentSlug() == null
                        || subagentsByConversation.getOrDefault(c.getId(), Set.of()).contains(f.subagentSlug()))
                .sorted(Comparator.comparing(ConversationEntity::getCreatedAt).reversed())
                .limit(limit)
                .map(c -> toSummary(c, agentsById.get(c.getAgentId()), toolsByConversation, subagentsByConversation))
                .toList();
    }

    private static String childSlug(String toolName) {
        if (toolName == null) {
            return null;
        }
        return toolName.startsWith(DELEGATION_TOOL_PREFIX) ? toolName.substring(DELEGATION_TOOL_PREFIX.length()) : toolName;
    }

    private ConversationSummary toSummary(
            ConversationEntity conversation,
            AgentEntity agent,
            Map<UUID, Set<String>> toolsByConversation,
            Map<UUID, Set<String>> subagentsByConversation) {
        List<ConversationMessageEntity> messages =
                conversationMessageRepository.findByConversationIdOrderByCreatedAtAsc(conversation.getId());
        Instant lastActivityAt = messages.isEmpty()
                ? conversation.getCreatedAt()
                : messages.get(messages.size() - 1).getCreatedAt();
        String preview = messages.isEmpty() ? null : truncate(messages.get(messages.size() - 1).getContent());
        List<String> toolsUsed = sortedNonNull(toolsByConversation.get(conversation.getId()));
        List<String> delegatedAgentSlugs = sortedNonNull(subagentsByConversation.get(conversation.getId()));
        return new ConversationSummary(
                conversation.getId(),
                conversation.getAgentId(),
                agent != null ? agent.getSlug() : null,
                agent != null ? agent.getName() : null,
                conversation.getPrincipalId(),
                conversation.getStatus(),
                conversation.getCurrentState() != null ? conversation.getCurrentState().name() : null,
                conversation.getCreatedAt(),
                messages.size(),
                lastActivityAt,
                preview,
                toolsUsed,
                delegatedAgentSlugs,
                conversation.getMetadata());
    }

    private static List<String> sortedNonNull(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream().filter(Objects::nonNull).sorted().toList();
    }

    private static String truncate(String content) {
        if (content == null) {
            return null;
        }
        return content.length() <= PREVIEW_MAX_LENGTH ? content : content.substring(0, PREVIEW_MAX_LENGTH) + "…";
    }

    /**
     * The full ordered timeline for one conversation: every message plus every execution-trace
     * span, translated into {@link TimelineEvent}s and sorted by real timestamp.
     */
    public ConversationTimeline getTimeline(UUID conversationId) {
        ConversationEntity conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found: " + conversationId));
        AgentEntity rootAgent = agentRepository.findById(conversation.getAgentId()).orElse(null);
        UUID environmentId = conversation.getEnvironmentId();

        List<TimelineEvent> events = new ArrayList<>();
        boolean sawRealStateUpdateTrace = false;

        Map<UUID, Optional<AgentEntity>> agentCache = new HashMap<>();
        Function<UUID, AgentEntity> agentOf = id -> id == null ? null
                : agentCache.computeIfAbsent(id, agentRepository::findById).orElse(null);
        for (ConversationMessageEntity message :
                conversationMessageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId)) {
            JsonNode agentRef = message.getMetadata() == null ? null : message.getMetadata().get("agent");
            UUID messageAgentId = agentRef == null ? null : parseUuid(TraceJsonFields.textField(agentRef, "id"));
            events.add(new TimelineEvent.MessageEvent(
                    "message", message.getCreatedAt(), message.getId(), message.getRole(), message.getContent(),
                    publicMessageMetadata(message.getMetadata()), messageAgentId,
                    agentRef == null ? null : TraceJsonFields.textField(agentRef, "slug"),
                    agentRef == null ? null : TraceJsonFields.textField(agentRef, "name")));
        }

        for (AgentExecutionTraceEntity trace : agentExecutionTraceRepository.findByConversationId(conversationId)) {
            switch (trace.getSpanType()) {
                case TOOL_CALL -> events.add(toToolCallEvent(trace, agentOf.apply(trace.getAgentId())));
                case RETRIEVAL -> events.add(toKbRetrievalEvent(trace, agentOf.apply(trace.getAgentId())));
                case DELEGATION -> events.addAll(toDelegationInvocationEvents(trace, environmentId));
                case AGENT_TRANSFER, AGENT_RETURN -> {
                    events.add(toRoutingEvent(trace, agentOf));
                    TimelineEvent.HopCapReachedEvent capped = toHopCapEvent(trace, agentOf);
                    if (capped != null) {
                        events.add(capped);
                    }
                }
                case GUARDRAIL -> events.add(toReplyCheckEvent(trace, agentOf.apply(trace.getAgentId())));
                case LLM_CALL -> events.addAll(toRootInvocationEvents(trace,
                        trace.getAgentId() != null && agentOf.apply(trace.getAgentId()) != null
                                ? agentOf.apply(trace.getAgentId()) : rootAgent));
                case CONVERSATION_INIT -> events.add(toConversationInitEvent(trace));
                case STATE_UPDATE -> {
                    events.add(toStateUpdateEvent(trace));
                    sawRealStateUpdateTrace = true;
                }
            }
        }

        // Fallback for a conversation created before real STATE_UPDATE trace rows existed at all
        // (see TimelineEvent's javadoc) — synthesizes from conversation_state's current-value-only
        // rows, exactly as this method always used to. Skipped entirely once ANY real STATE_UPDATE
        // trace row is present for this conversation, since every state.set(...) always goes through
        // ToolVariablesPortImpl now — a real row existing for one key implies the conversation is
        // past the cutover, not that other keys should still be synthesized.
        if (!sawRealStateUpdateTrace) {
            for (ConversationStateEntity state : conversationStateRepository.findById_ConversationId(conversationId)) {
                events.add(new TimelineEvent.StateUpdateEvent(
                        "state_update", state.getUpdatedAt(), null, null, state.getId().getKey(), null, state.getValue(), null));
            }
        }

        for (ConversationHandoffEventEntity marker :
                handoffEventRepository.findByConversationIdOrderByCreatedAtAsc(conversationId)) {
            events.add(new TimelineEvent.HandoffEvent(
                    "handoff", marker.getCreatedAt(), marker.getHandoffId(), marker.getKind(), marker.getDetail()));
        }

        events.sort(Comparator.comparing(TimelineEvent::timestamp));

        return new ConversationTimeline(
                conversation.getId(),
                conversation.getAgentId(),
                rootAgent != null ? rootAgent.getSlug() : null,
                rootAgent != null ? rootAgent.getName() : null,
                environmentId,
                conversation.getPrincipalId(),
                conversation.getStatus(),
                conversation.getCurrentState() != null ? conversation.getCurrentState().name() : null,
                conversation.getCreatedAt(),
                events,
                conversation.getMetadata(),
                conversation.getActiveAgentStack());
    }

    private static UUID parseUuid(String value) {
        try {
            return value == null || value.isBlank() ? null : UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private TimelineEvent.AgentRoutingEvent toRoutingEvent(AgentExecutionTraceEntity trace,
                                                           Function<UUID, AgentEntity> agentOf) {
        JsonNode payload = trace.getOutput() != null ? trace.getOutput() : trace.getInput();
        UUID from = parseUuid(TraceJsonFields.textField(payload, "fromAgentId"));
        UUID to = parseUuid(TraceJsonFields.textField(payload, "toAgentId"));
        AgentEntity fromAgent = agentOf.apply(from);
        AgentEntity toAgent = agentOf.apply(to);
        return new TimelineEvent.AgentRoutingEvent(
                trace.getSpanType() == SpanType.AGENT_TRANSFER ? "agent_transfer" : "agent_return",
                trace.getStartedAt(), trace.getId(), trace.getParentTraceId(),
                from, fromAgent == null ? null : fromAgent.getSlug(), fromAgent == null ? null : fromAgent.getName(),
                to, toAgent == null ? null : toAgent.getSlug(), toAgent == null ? null : toAgent.getName(),
                TraceJsonFields.textField(payload, "reason"),
                payload != null && payload.path("capped").asBoolean(false),
                payload != null && payload.path("oneShot").asBoolean(false),
                payload != null && payload.path("reset").asBoolean(false));
    }

    /** The {@code hop_cap_reached} marker carried by a capped routing row, or null. */
    private static TimelineEvent.HopCapReachedEvent toHopCapEvent(AgentExecutionTraceEntity trace,
                                                                 Function<UUID, AgentEntity> agentOf) {
        JsonNode payload = trace.getOutput() != null ? trace.getOutput() : trace.getInput();
        JsonNode marker = payload == null ? null : payload.get("hopCapReached");
        if (marker == null || !marker.isObject()) {
            return null;
        }
        UUID agentId = parseUuid(marker.path("agent").path("id").asText(null));
        AgentEntity agent = agentOf.apply(agentId);
        return new TimelineEvent.HopCapReachedEvent("hop_cap_reached", trace.getStartedAt(), trace.getId(), agentId,
                agent == null ? marker.path("agent").path("slug").asText(null) : agent.getSlug(),
                agent == null ? marker.path("agent").path("name").asText(null) : agent.getName(),
                marker.path("hops").asInt(0), marker.path("maxHops").asInt(0), marker.path("fallback").asBoolean(false));
    }

    /** A message row's metadata as shown on the timeline: internal {@code modelInput} (what the model saw) removed. */
    private static JsonNode publicMessageMetadata(JsonNode metadata) {
        if (metadata == null || !metadata.isObject() || metadata.isEmpty()) {
            return null;
        }
        if (!metadata.has("modelInput")) {
            return metadata;
        }
        ObjectNode copy = ((ObjectNode) metadata).deepCopy();
        copy.remove("modelInput");
        return copy.isEmpty() ? null : copy;
    }

    /**
     * Shallow key-set merge onto {@code conversations.metadata} — the entire scaffold this pass
     * ships for a future non-participating writer (e.g. an intent classifier) to attach structured
     * data to a conversation without another schema change; no classifier role/pipeline exists yet.
     * "Shallow" means each top-level key in {@code patch} fully replaces whatever value already sits
     * at that key (no recursive/deep merge of nested objects) — the simplest semantics that still
     * let an unrelated future writer add its own top-level key without clobbering another writer's,
     * while staying a single {@code UPDATE} with no read-modify-write race protection beyond that
     * (adequate for a scaffold with no real writer yet).
     */
    public ConversationSummary mergeMetadata(UUID conversationId, Map<String, Object> patch) {
        ConversationEntity conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found: " + conversationId));

        ObjectNode merged = conversation.getMetadata() != null && conversation.getMetadata().isObject()
                ? conversation.getMetadata().deepCopy()
                : objectMapper.createObjectNode();
        if (patch != null) {
            patch.forEach((key, value) -> merged.set(key, objectMapper.valueToTree(value)));
        }
        conversation.setMetadata(merged);
        ConversationEntity saved = conversationRepository.save(conversation);

        AgentEntity agent = agentRepository.findById(saved.getAgentId()).orElse(null);
        Set<String> toolsUsed = agentExecutionTraceRepository
                .findByConversationIdInAndSpanTypeOrderByStartedAtDesc(List.of(conversationId), SpanType.TOOL_CALL).stream()
                .map(t -> TraceJsonFields.textField(t.getInput(), "name"))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<String> delegatedAgentSlugs = agentExecutionTraceRepository
                .findByConversationIdInAndSpanTypeOrderByStartedAtDesc(List.of(conversationId), SpanType.DELEGATION).stream()
                .map(t -> childSlug(TraceJsonFields.textField(t.getInput(), "name")))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return toSummary(saved, agent, Map.of(conversationId, toolsUsed), Map.of(conversationId, delegatedAgentSlugs));
    }

    private TimelineEvent.ToolCallEvent toToolCallEvent(AgentExecutionTraceEntity trace, AgentEntity agent) {
        String toolName = TraceJsonFields.textField(trace.getInput(), "name");
        JsonNode arguments = TraceJsonFields.reparse(objectMapper, TraceJsonFields.fieldOrNull(trace.getInput(), "arguments"));
        JsonNode result = TraceJsonFields.reparse(objectMapper, TraceJsonFields.fieldOrNull(trace.getOutput(), "result"));
        return new TimelineEvent.ToolCallEvent(
                "tool_call", trace.getStartedAt(), trace.getId(), trace.getParentTraceId(),
                toolName, arguments, result, trace.getLatencyMs(), trace.getError(),
                trace.getAgentId(), agent == null ? null : agent.getSlug(), agent == null ? null : agent.getName());
    }

    private TimelineEvent.ConversationInitEvent toConversationInitEvent(AgentExecutionTraceEntity trace) {
        return new TimelineEvent.ConversationInitEvent(
                "conversation_init", trace.getStartedAt(), trace.getId(), trace.getOutput());
    }

    private TimelineEvent.StateUpdateEvent toStateUpdateEvent(AgentExecutionTraceEntity trace) {
        String key = TraceJsonFields.textField(trace.getOutput(), "key");
        JsonNode beforeValue = TraceJsonFields.fieldOrNull(trace.getOutput(), "beforeValue");
        JsonNode afterValue = TraceJsonFields.fieldOrNull(trace.getOutput(), "afterValue");
        return new TimelineEvent.StateUpdateEvent(
                "state_update", trace.getStartedAt(), trace.getId(), trace.getParentTraceId(),
                key, beforeValue != null && !beforeValue.isNull() ? beforeValue : null, afterValue,
                TraceJsonFields.textField(trace.getOutput(), "actor"));
    }

    /** A {@code GUARDRAIL} row (reply checks, docs/reply-guardrails.md) as a {@code reply_check} event. */
    private TimelineEvent.ReplyCheckEvent toReplyCheckEvent(AgentExecutionTraceEntity trace, AgentEntity agent) {
        JsonNode out = trace.getOutput();
        JsonNode tokens = TraceJsonFields.fieldOrNull(out, "tokens");
        JsonNode empty = JsonNodeFactory.instance.arrayNode();
        JsonNode checks = TraceJsonFields.fieldOrNull(out, "checks");
        JsonNode violations = TraceJsonFields.fieldOrNull(out, "violations");
        JsonNode finalViolations = TraceJsonFields.fieldOrNull(out, "finalViolations");
        return new TimelineEvent.ReplyCheckEvent(
                "reply_check", trace.getStartedAt(), trace.getId(), trace.getParentTraceId(),
                TraceJsonFields.textField(out, "outcome"),
                checks == null ? empty : checks,
                violations == null ? empty : violations,
                finalViolations == null ? empty : finalViolations,
                out == null ? 0 : out.path("attempts").asInt(0),
                trace.getLatencyMs(),
                tokens == null || !tokens.path("input").isNumber() ? null : tokens.get("input").asInt(),
                tokens == null || !tokens.path("output").isNumber() ? null : tokens.get("output").asInt(),
                trace.getAgentId(), agent == null ? null : agent.getSlug(), agent == null ? null : agent.getName());
    }

    private TimelineEvent.KbRetrievalEvent toKbRetrievalEvent(AgentExecutionTraceEntity trace, AgentEntity agent) {
        JsonNode sources = TraceJsonFields.fieldOrNull(trace.getOutput(), "sources");
        int count = sources != null && sources.isArray() ? sources.size() : 0;
        return new TimelineEvent.KbRetrievalEvent(
                "kb_retrieval", trace.getStartedAt(), trace.getId(), trace.getParentTraceId(), sources, count,
                TraceJsonFields.fieldOrNull(trace.getOutput(), "weakHit") == null ? null
                        : TraceJsonFields.fieldOrNull(trace.getOutput(), "weakHit").asBoolean(),
                trace.getAgentId(), agent == null ? null : agent.getSlug(), agent == null ? null : agent.getName());
    }

    /**
     * One {@code DELEGATION} span (a {@code delegate_to_<slug>} tool call) becomes a start/end pair
     * of {@code agent_invocation_*} events rather than a {@code tool_call} — this is the "subagent
     * invocation" marker the x-ray/transcript views render as a block, not a plain tool card.
     */
    private List<TimelineEvent> toDelegationInvocationEvents(AgentExecutionTraceEntity trace, UUID environmentId) {
        String toolName = TraceJsonFields.textField(trace.getInput(), "name");
        String childSlug = toolName != null && toolName.startsWith(DELEGATION_TOOL_PREFIX)
                ? toolName.substring(DELEGATION_TOOL_PREFIX.length())
                : toolName;
        Optional<AgentEntity> childAgent = childSlug != null
                ? agentRepository.findByEnvironmentIdAndSlug(environmentId, childSlug)
                : Optional.empty();
        UUID childAgentId = childAgent.map(AgentEntity::getId).orElse(null);
        String childName = childAgent.map(AgentEntity::getName).orElse(childSlug);

        JsonNode input = TraceJsonFields.reparse(objectMapper, TraceJsonFields.fieldOrNull(trace.getInput(), "arguments"));
        List<TimelineEvent> result = new ArrayList<>(2);
        result.add(new TimelineEvent.AgentInvocationStartEvent(
                "agent_invocation_start", trace.getStartedAt(), trace.getId(), trace.getParentTraceId(),
                childAgentId, childSlug, childName, false, input));

        if (trace.getOutput() != null || trace.getError() != null) {
            JsonNode output = TraceJsonFields.reparse(objectMapper, TraceJsonFields.fieldOrNull(trace.getOutput(), "result"));
            result.add(new TimelineEvent.AgentInvocationEndEvent(
                    "agent_invocation_end", endTimestamp(trace), trace.getId(), trace.getParentTraceId(),
                    childAgentId, childSlug, childName, false, trace.getLatencyMs(), output, trace.getError()));
        }
        return result;
    }

    /** One {@code LLM_CALL} span is the conversation's own agent's turn — the "root" invocation. */
    private List<TimelineEvent> toRootInvocationEvents(AgentExecutionTraceEntity trace, AgentEntity rootAgent) {
        String slug = rootAgent != null ? rootAgent.getSlug() : null;
        String name = rootAgent != null ? rootAgent.getName() : null;

        List<TimelineEvent> result = new ArrayList<>(2);
        result.add(new TimelineEvent.AgentInvocationStartEvent(
                "agent_invocation_start", trace.getStartedAt(), trace.getId(), trace.getParentTraceId(),
                trace.getAgentId(), slug, name, true, trace.getInput()));

        if (trace.getOutput() != null || trace.getError() != null) {
            result.add(new TimelineEvent.AgentInvocationEndEvent(
                    "agent_invocation_end", endTimestamp(trace), trace.getId(), trace.getParentTraceId(),
                    trace.getAgentId(), slug, name, true, trace.getLatencyMs(), trace.getOutput(), trace.getError()));
        }
        return result;
    }

    private static Instant endTimestamp(AgentExecutionTraceEntity trace) {
        return trace.getLatencyMs() != null
                ? trace.getStartedAt().plusMillis(trace.getLatencyMs())
                : trace.getStartedAt();
    }

}
