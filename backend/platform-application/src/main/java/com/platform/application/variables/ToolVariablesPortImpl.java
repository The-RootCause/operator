package com.platform.application.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.clock.SystemVariablesService;
import com.platform.application.environment.EnvironmentVariableService;
import com.platform.langchain4j.observability.AgentInvocationSpanRegistry;
import com.platform.langchain4j.variables.ToolVariablesPort;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Real, persistence-backed implementation of {@code platform-langchain4j}'s {@link
 * ToolVariablesPort} — the same "define the port in the lower module, implement it here against
 * repositories" inversion this module already uses for {@code platform-github-sync}'s
 * {@code EnvironmentLookup}/{@code GitHubInstallationResolver} (see this module's own
 * {@code CLAUDE.md}).
 */
@Component
public class ToolVariablesPortImpl implements ToolVariablesPort {

    private static final Logger log = LoggerFactory.getLogger(ToolVariablesPortImpl.class);

    private final EnvironmentVariableService environmentVariableService;
    private final ConversationStateRepository conversationStateRepository;
    private final ConversationRepository conversationRepository;
    private final AgentExecutionTraceRepository agentExecutionTraceRepository;
    private final AgentInvocationSpanRegistry agentInvocationSpanRegistry;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<SystemVariablesService> systemVariablesService;

    public ToolVariablesPortImpl(
            EnvironmentVariableService environmentVariableService,
            ConversationStateRepository conversationStateRepository,
            ConversationRepository conversationRepository,
            AgentExecutionTraceRepository agentExecutionTraceRepository,
            AgentInvocationSpanRegistry agentInvocationSpanRegistry,
            ObjectMapper objectMapper,
            ObjectProvider<SystemVariablesService> systemVariablesService) {
        this.systemVariablesService = systemVariablesService;
        this.environmentVariableService = environmentVariableService;
        this.conversationStateRepository = conversationStateRepository;
        this.conversationRepository = conversationRepository;
        this.agentExecutionTraceRepository = agentExecutionTraceRepository;
        this.agentInvocationSpanRegistry = agentInvocationSpanRegistry;
        this.objectMapper = objectMapper;
    }

    @Override
    public JsonNode loadEnvironmentVariables(UUID environmentId) {
        ObjectNode node = objectMapper.createObjectNode();
        if (environmentId == null) {
            return node;
        }
        environmentVariableService.resolveDecryptedValues(environmentId).forEach(node::put);
        return node;
    }

    @Override
    public Map<String, String> loadSecretEnvironmentVariables(UUID environmentId) {
        return environmentId == null ? Map.of() : environmentVariableService.resolveDecryptedSecretValues(environmentId);
    }

    /** Fresh {@code system.*} values for this call (see {@code SystemVariablesService}); {@code {}} when absent. */
    @Override
    public JsonNode loadSystemVariables(UUID conversationId, UUID environmentId) {
        SystemVariablesService system = systemVariablesService.getIfAvailable();
        if (system == null) {
            return objectMapper.createObjectNode();
        }
        return system.compute(conversationId, environmentId);
    }

    @Override
    public JsonNode loadConversationState(UUID conversationId) {
        ObjectNode node = objectMapper.createObjectNode();
        if (conversationId == null) {
            return node;
        }
        for (ConversationStateEntity entity : conversationStateRepository.findById_ConversationId(conversationId)) {
            node.set(entity.getId().getKey(), entity.getValue());
        }
        return node;
    }

    /**
     * Persists a mid-conversation {@code state.set(...)} write (from a {@code JAVASCRIPT} tool) AND
     * — per the "debug should trace those too" requirement — records it as a real, real-before-value
     * {@code STATE_UPDATE} trace row and, when this conversation has a currently-open agent/tool
     * invocation, an OTel span event on it too (so a state change is visible in the exported trace, not just
     * the app's own Debug tab). State persistence itself never depends on either of those two
     * side-effects succeeding — see the two {@code try/catch}es below: a tracing/observability
     * failure must never lose a real state write.
     *
     * <p><b>{@code beforeValue} is now real</b> (previously always {@code null} — see
     * {@code TimelineEvent}'s old class javadoc): read the existing row before it's overwritten.
     *
     * <p><b>{@code parentTraceId} is a best-effort heuristic</b>, not a precise parent: this method
     * has no {@code ExecutionContext}/trace-id of its own threaded to it (unlike
     * {@code DelegatingSubagentTool}, which has {@link com.platform.langchain4j.ExecutionContext
     * #rootTraceId()} available) — see {@link AgentExecutionTraceRepository
     * #findTopByConversationIdOrderByStartedAtDesc} for why "the most recently started trace for
     * this conversation" is a reasonable stand-in.
     */
    @Override
    @Transactional
    public void saveConversationState(UUID conversationId, Map<String, JsonNode> writes) {
        saveConversationState(conversationId, writes, null);
    }

    /**
     * {@link #saveConversationState(UUID, Map)} with an {@code actor} label recorded on each
     * {@code STATE_UPDATE} trace payload ({@code "actor": "runtime:rtk_live_abc"} for the runtime
     * transcript state API, a user id for {@code PATCH .../state}); {@code null} = no actor field
     * (a tool's own {@code state.set}).
     */
    @Transactional
    public void saveConversationState(UUID conversationId, Map<String, JsonNode> writes, String actor) {
        if (conversationId == null || writes == null || writes.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        UUID agentId = conversationRepository.findById(conversationId).map(ConversationEntity::getAgentId).orElse(null);
        UUID parentTraceId = agentExecutionTraceRepository.findTopByConversationIdOrderByStartedAtDesc(conversationId)
                .map(AgentExecutionTraceEntity::getId)
                .orElse(null);

        writes.forEach((key, value) -> {
            ConversationStateId id = new ConversationStateId(conversationId, key);
            Optional<ConversationStateEntity> existing = conversationStateRepository.findById(id);
            JsonNode beforeValue = existing.map(ConversationStateEntity::getValue).orElse(null);
            ConversationStateEntity entity = existing.orElseGet(() -> ConversationStateEntity.builder().id(id).build());
            entity.setValue(value);
            entity.setUpdatedAt(now);
            conversationStateRepository.save(entity);

            if (agentId != null) {
                try {
                    recordStateUpdateTrace(conversationId, agentId, parentTraceId, key, beforeValue, value, now, actor);
                } catch (RuntimeException e) {
                    log.warn("Failed to record STATE_UPDATE trace for conversation {} key '{}' — state write itself "
                            + "still succeeded.", conversationId, key, e);
                }
            }
            recordStateUpdateSpanEvent(conversationId, key, beforeValue, value);
        });
    }

    /**
     * Removes {@code keys} from a conversation's {@code conversation_state} (a {@code null} value in
     * a {@code PATCH /api/v1/conversations/{id}/state} merge or a Voiceflow {@code state.variables}
     * update), recording each real removal as a {@code STATE_UPDATE} trace row with
     * {@code afterValue = null} — the same timeline/observability trail {@link #saveConversationState}
     * leaves for a write. Absent keys are a no-op (no trace row). Not part of {@link ToolVariablesPort}:
     * a sandboxed JS tool can't delete keys, only the platform's own state API can.
     */
    @Transactional
    public void deleteConversationState(UUID conversationId, Collection<String> keys) {
        deleteConversationState(conversationId, keys, null);
    }

    /** {@link #deleteConversationState(UUID, java.util.Collection)} with an actor label (see the 3-arg save). */
    @Transactional
    public void deleteConversationState(UUID conversationId, Collection<String> keys, String actor) {
        if (conversationId == null || keys == null || keys.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        UUID agentId = conversationRepository.findById(conversationId).map(ConversationEntity::getAgentId).orElse(null);
        UUID parentTraceId = agentExecutionTraceRepository.findTopByConversationIdOrderByStartedAtDesc(conversationId)
                .map(AgentExecutionTraceEntity::getId)
                .orElse(null);
        for (String key : keys) {
            ConversationStateId id = new ConversationStateId(conversationId, key);
            Optional<ConversationStateEntity> existing = conversationStateRepository.findById(id);
            if (existing.isEmpty()) {
                continue;
            }
            JsonNode beforeValue = existing.get().getValue();
            conversationStateRepository.delete(existing.get());
            if (agentId != null) {
                try {
                    recordStateUpdateTrace(conversationId, agentId, parentTraceId, key, beforeValue, null, now, actor);
                } catch (RuntimeException e) {
                    log.warn("Failed to record STATE_UPDATE trace for conversation {} key '{}' removal.", conversationId, key, e);
                }
            }
            recordStateUpdateSpanEvent(conversationId, key, beforeValue, null);
        }
    }

    private void recordStateUpdateTrace(
            UUID conversationId, UUID agentId, UUID parentTraceId, String key, JsonNode beforeValue, JsonNode afterValue,
            Instant now, String actor) {
        AgentExecutionTraceEntity trace = AgentExecutionTraceEntity.builder()
                .conversationId(conversationId)
                .agentId(agentId)
                .parentTraceId(parentTraceId)
                .spanType(SpanType.STATE_UPDATE)
                .output(stateUpdatePayload(key, beforeValue, afterValue, actor))
                .startedAt(now)
                .build();
        agentExecutionTraceRepository.save(trace);
    }

    private ObjectNode stateUpdatePayload(String key, JsonNode beforeValue, JsonNode afterValue, String actor) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("key", key);
        payload.set("beforeValue", beforeValue != null ? beforeValue : objectMapper.nullNode());
        payload.set("afterValue", afterValue != null ? afterValue : objectMapper.nullNode());
        if (actor != null) {
            payload.put("actor", actor);
        }
        return payload;
    }

    /**
     * "Even for handover in observability as well": a state change gets a real OTel span event
     * ({@code state.update}, with the key + before/after values as attributes) on whichever
     * agent/tool invocation is currently open for this conversation — found via
     * {@link AgentInvocationSpanRegistry#activeSpanForConversation}, the same per-conversation
     * "what's on top right now" stack the delegation-boundary trace-nesting fix already built.
     * No-op (not an error) when nothing is currently open — a state write genuinely can happen
     * outside any turn in principle, and this is purely additive observability, never a correctness
     * requirement.
     */
    private void recordStateUpdateSpanEvent(UUID conversationId, String key, JsonNode beforeValue, JsonNode afterValue) {
        Optional<Span> activeSpan = agentInvocationSpanRegistry.activeSpanForConversation(conversationId);
        if (activeSpan.isEmpty()) {
            return;
        }
        Attributes attributes = Attributes.of(
                AttributeKey.stringKey("state.key"), key,
                AttributeKey.stringKey("state.before"), beforeValue != null ? beforeValue.toString() : "null",
                AttributeKey.stringKey("state.after"), afterValue != null ? afterValue.toString() : "null");
        activeSpan.get().addEvent("state.update", attributes);
    }
}
