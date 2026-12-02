package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.clock.ClockPin;
import com.platform.application.environment.StateVariableService;
import com.platform.application.environment.StateVariableSummary;
import com.platform.application.function.FunctionHookService;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.domain.EnvironmentScope;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Creates conversations (the {@code startConversation*} half of {@link ChatExecutionService}): the
 * {@code conversations} row (with its replay clock pin), the {@code CONVERSATION_INIT} trace, the
 * initial {@code conversation_state} seeding (declared defaults overlaid with the caller's initial
 * state), the {@code conversation.start} audit row, the {@code conversation.started} webhook and,
 * last, the synchronous {@code conversation.started} function hook whose outputs become the
 * conversation's opening assistant messages.
 */
@Component
public class ConversationStarter {

    private final AgentRepository agentRepository;
    private final ConversationRepository conversationRepository;
    private final AgentExecutionTraceRepository agentExecutionTraceRepository;
    private final ConversationStateRepository conversationStateRepository;
    private final StateVariableService stateVariableService;
    private final AuditService auditService;
    private final WebhookDeliveryService webhookDeliveryService;
    private final GitChangeProposalService gitChangeProposalService;
    private final ChatContextLookup lookup;
    private final ObjectMapper objectMapper;

    public ConversationStarter(AgentRepository agentRepository, ConversationRepository conversationRepository,
                               AgentExecutionTraceRepository agentExecutionTraceRepository,
                               ConversationStateRepository conversationStateRepository,
                               StateVariableService stateVariableService, AuditService auditService,
                               WebhookDeliveryService webhookDeliveryService,
                               GitChangeProposalService gitChangeProposalService, ChatContextLookup lookup,
                               ObjectMapper objectMapper) {
        this.agentRepository = agentRepository;
        this.conversationRepository = conversationRepository;
        this.agentExecutionTraceRepository = agentExecutionTraceRepository;
        this.conversationStateRepository = conversationStateRepository;
        this.stateVariableService = stateVariableService;
        this.auditService = auditService;
        this.webhookDeliveryService = webhookDeliveryService;
        this.gitChangeProposalService = gitChangeProposalService;
        this.lookup = lookup;
        this.objectMapper = objectMapper;
    }

    /**
     * See {@link ChatExecutionService#startConversation(UUID, String, Map, ClockPin)}. The pin is
     * stored on the row at creation — the only time it can be set — so everything that runs during
     * creation already reads the pinned {@link com.platform.application.clock.ConversationClock}.
     */
    UUID startConversation(UUID agentId, String principalId, Map<String, JsonNode> initialState, ClockPin clockPin) {
        AgentEntity agentEntity = agentRepository.findById(agentId)
                .orElseThrow(() -> new IllegalArgumentException("Agent not found: " + agentId));

        ConversationEntity conversation = ConversationEntity.builder()
                .agentId(agentId)
                .environmentId(agentEntity.getEnvironmentId())
                .principalId(principalId)
                .status("ACTIVE")
                .createdAt(Instant.now())
                .clockOverride(clockPin == null ? null : clockPin.override())
                .clockFrozen(clockPin != null && clockPin.frozen())
                .build();
        conversation = conversationRepository.save(conversation);

        // Moved up (used to run after the state seeding) so its branch_name/alias is
        // available for the new CONVERSATION_INIT trace row below.
        EnvironmentContext environmentContext = lookup.environmentContextFor(agentEntity.getEnvironmentId());

        UUID initTraceId = recordConversationInit(
                conversation.getId(), agentId, principalId, agentEntity.getEnvironmentId(), environmentContext.alias());
        seedInitialState(conversation.getId(), agentEntity.getEnvironmentId(), agentId, initTraceId,
                initialState == null ? Map.of() : initialState);

        EnvironmentScope scope = environmentContext.scope();
        auditService.record(ActorType.USER, principalId, "conversation.start", "conversation", conversation.getId(),
                null, null, null, null, scope.orgId(), scope.projectId(), scope.environmentId());

        webhookDeliveryService.deliver(
                scope.environmentId(), environmentContext.alias(), WebhookEventType.CONVERSATION_STARTED,
                Map.of("principalId", principalId), conversation.getId(), agentId);

        // conversation.started functions (docs/functions.md "Conversation hooks"): synchronous, slug
        // order, once per conversation; their outputs become the first assistant messages. Fail open.
        FunctionHookService hooks = lookup.functionHooks();
        if (hooks != null) {
            hooks.onConversationStarted(conversation.getId());
        }
        return conversation.getId();
    }

    /**
     * See {@link ChatExecutionService#startConversationForEnvironment(UUID, String, Map, ClockPin)}:
     * resolves (auto-provisioning if necessary) the environment's main agent, then starts a
     * conversation against it.
     */
    UUID startConversationForEnvironment(UUID environmentId, String principalId, Map<String, JsonNode> initialState,
                                         ClockPin clockPin) {
        UUID mainAgentId = gitChangeProposalService.getOrCreateMainAgent(environmentId, principalId);
        return startConversation(mainAgentId, principalId, initialState, clockPin);
    }

    /**
     * Records a new conversation's creation as a real, root ({@code parentTraceId = null})
     * {@code CONVERSATION_INIT} trace row — previously nothing was recorded here at all (see the
     * "debug should trace those too" investigation this closes: conversation creation produced zero
     * {@code agent_execution_traces} rows and zero OTel spans). No OTel span is created for
     * this event deliberately: there is no agent/LLM invocation running yet at conversation-creation
     * time for a span to represent or nest under — {@code AgentInvocationSpanRegistry}'s
     * per-conversation stack is empty until the first turn's {@code agent.invoke} span opens, so
     * forcing a span here would mean either a second, disconnected root trace (no better than not
     * recording it) or inventing a synthetic parent that doesn't correspond to real work. The
     * conversation-init metadata is real and queryable via the app's own Debug tab either way.
     */
    private UUID recordConversationInit(
            UUID conversationId, UUID agentId, String principalId, UUID environmentId, String branch) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("principalId", principalId);
        metadata.put("environmentId", environmentId.toString());
        if (branch != null) {
            metadata.put("branch", branch);
        }
        AgentExecutionTraceEntity trace = AgentExecutionTraceEntity.builder()
                .conversationId(conversationId)
                .agentId(agentId)
                .spanType(SpanType.CONVERSATION_INIT)
                .output(metadata)
                .startedAt(Instant.now())
                .build();
        return agentExecutionTraceRepository.save(trace).getId();
    }

    /**
     * Seeds {@code conversation_state} rows for a brand-new conversation: declared defaults, then
     * the caller's validated initial state on top (see
     * {@link ChatExecutionService#startConversation(UUID, String, Map)}; each seeded key's
     * {@code STATE_UPDATE} trace carries {@code source: "default"|"initial"}).
     * Defaults come from every
     * {@code state_variable_declarations} row (see {@link StateVariableService}) that has a
     * {@code default_value} set, so {@code {{state.key}}} resolves to the declared default from
     * turn one instead of being empty/missing until something later sets it. Only ever called at
     * conversation creation, before any turn has run — a brand-new conversation id can have no
     * pre-existing {@code conversation_state} rows, so this never overwrites state a running
     * conversation has already set for itself (a real requirement: this must not re-apply on every
     * turn, only once, at creation).
     *
     * <p>Also now records a real {@code STATE_UPDATE} trace row per seeded key ({@code
     * parentTraceId = initTraceId}, {@code beforeValue = null} since this is a fresh conversation) —
     * previously this seeding produced no trace row at all; the frontend's "Initial state" banner
     * was synthesized live, per-request, from the current {@code conversation_state} rows (see
     * {@code ConversationService.getTimeline}'s updated handling, which now reads these real
     * rows instead, falling back to that synthesis only for a conversation created before this
     * change).
     */
    private void seedInitialState(UUID conversationId, UUID environmentId, UUID agentId, UUID initTraceId,
                                  Map<String, JsonNode> initialState) {
        List<StateVariableSummary> declarations = stateVariableService.listByEnvironment(environmentId);
        Instant now = Instant.now();
        // Merge order: declared defaults < caller-provided initial state (a null removes the default).
        Map<String, JsonNode> effective = new LinkedHashMap<>();
        Map<String, String> sources = new HashMap<>();
        for (StateVariableSummary declaration : declarations) {
            if (declaration.defaultValue() != null && !declaration.defaultValue().isNull()) {
                effective.put(declaration.key(), declaration.defaultValue());
                sources.put(declaration.key(), "default");
            }
        }
        initialState.forEach((key, value) -> {
            if (value == null || value.isNull()) {
                effective.remove(key);
            } else {
                effective.put(key, value);
                sources.put(key, "initial");
            }
        });
        for (Map.Entry<String, JsonNode> entry : effective.entrySet()) {
            ConversationStateEntity entity = ConversationStateEntity.builder()
                    .id(new ConversationStateId(conversationId, entry.getKey()))
                    .value(entry.getValue())
                    .updatedAt(now)
                    .build();
            conversationStateRepository.save(entity);

            ObjectNode payload = objectMapper.createObjectNode();
            payload.put("key", entry.getKey());
            payload.set("beforeValue", objectMapper.nullNode());
            payload.set("afterValue", entry.getValue());
            payload.put("source", sources.get(entry.getKey()));
            AgentExecutionTraceEntity stateTrace = AgentExecutionTraceEntity.builder()
                    .conversationId(conversationId)
                    .agentId(agentId)
                    .parentTraceId(initTraceId)
                    .spanType(SpanType.STATE_UPDATE)
                    .output(payload)
                    .startedAt(now)
                    .build();
            agentExecutionTraceRepository.save(stateTrace);
        }
    }
}
