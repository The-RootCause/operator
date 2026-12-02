package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.chat.routing.AgentRouter;
import com.platform.application.lifecycle.ConversationLifecycleService;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.domain.Agent;
import com.platform.domain.EnvironmentScope;
import com.platform.langchain4j.cache.PromptCacheUsage;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import com.platform.persistence.jpa.entity.ConversationTurnState;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.content.Content;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Everything a streamed turn writes: the user message (+ {@code conversation.message} audit and
 * {@code message.received} webhook), each hop's {@code LLM_CALL} trace and assistant message,
 * {@code TOOL_CALL}/{@code DELEGATION}/{@code RETRIEVAL}/{@code AGENT_TRANSFER}/{@code AGENT_RETURN}
 * trace rows, the hop-cap fallback reply, {@code conversations.current_state} transitions, turn
 * errors, and the turn's end (audit, {@code message.sent} webhook, IDLE, {@code end_conversation}).
 *
 * <p>Retrieved RAG content ({@code TokenStream#onRetrieved}) — previously discarded — is recorded as
 * a {@code RETRIEVAL} trace span, per langchain4j's {@code ai-services} guidance that a service's
 * retrieved sources are metadata worth capturing (the same information {@code Result#sources()}
 * carries for the non-streaming return-type convention).
 */
@Component
public class TurnPersistence {

    private static final Logger log = LoggerFactory.getLogger(TurnPersistence.class);

    /** Reserved state key: truthy after a turn = end the conversation (docs/functions.md). */
    static final String END_CONVERSATION_STATE_KEY = "end_conversation";

    private final ConversationRepository conversationRepository;
    private final ConversationMessageRepository conversationMessageRepository;
    private final AgentExecutionTraceRepository agentExecutionTraceRepository;
    private final ConversationStateRepository conversationStateRepository;
    private final AuditService auditService;
    private final WebhookDeliveryService webhookDeliveryService;
    private final ObjectMapper objectMapper;
    /** Lazy and optional: ends the conversation when {@code end_conversation} is set. */
    private final ObjectProvider<ConversationLifecycleService> lifecycleService;

    public TurnPersistence(ConversationRepository conversationRepository,
                           ConversationMessageRepository conversationMessageRepository,
                           AgentExecutionTraceRepository agentExecutionTraceRepository,
                           ConversationStateRepository conversationStateRepository, AuditService auditService,
                           WebhookDeliveryService webhookDeliveryService, ObjectMapper objectMapper,
                           ObjectProvider<ConversationLifecycleService> lifecycleService) {
        this.conversationRepository = conversationRepository;
        this.conversationMessageRepository = conversationMessageRepository;
        this.agentExecutionTraceRepository = agentExecutionTraceRepository;
        this.conversationStateRepository = conversationStateRepository;
        this.auditService = auditService;
        this.webhookDeliveryService = webhookDeliveryService;
        this.objectMapper = objectMapper;
        this.lifecycleService = lifecycleService;
    }

    /** A hop's {@code LLM_CALL} trace row, saved right before its assembly and model call. */
    AgentExecutionTraceEntity startLlmCall(UUID conversationId, UUID agentId, String userMessage) {
        return agentExecutionTraceRepository.save(AgentExecutionTraceEntity.builder()
                .conversationId(conversationId)
                .agentId(agentId)
                .spanType(SpanType.LLM_CALL)
                .input(objectMapper.valueToTree(Map.of("message", userMessage)))
                .startedAt(Instant.now())
                .build());
    }

    /** Records {@code error} onto the {@code LLM_CALL} trace row (attributed to that hop's agent). */
    void recordLlmCallError(UUID llmTraceId, Throwable error) {
        agentExecutionTraceRepository.findById(llmTraceId).ifPresent(trace -> {
            trace.setError(String.valueOf(error.getMessage()));
            agentExecutionTraceRepository.save(trace);
        });
    }

    /**
     * The turn's user message row (its id added to {@code turnMessageIds}), then the
     * {@code conversation.message} audit row and the {@code message.received} webhook.
     */
    void recordUserMessage(ConversationEntity conversation, String userMessage, TurnExtras extras,
                           EnvironmentContext environmentContext, UUID agentId, Set<UUID> turnMessageIds) {
        UUID conversationId = conversation.getId();
        EnvironmentScope scope = environmentContext.scope();
        ConversationMessageEntity userMsg = conversationMessageRepository.save(ConversationMessageEntity.builder()
                .conversationId(conversationId)
                .role("user")
                .content(userMessage)
                .metadata(userMessageMetadata(extras))
                .createdAt(Instant.now())
                .build());
        if (userMsg != null && userMsg.getId() != null) {
            turnMessageIds.add(userMsg.getId());
        }
        auditService.record(ActorType.USER, conversation.getPrincipalId(), "conversation.message",
                "conversation", conversationId, null, null, null, null,
                scope.orgId(), scope.projectId(), scope.environmentId());
        webhookDeliveryService.deliver(
                scope.environmentId(), environmentContext.alias(), WebhookEventType.MESSAGE_RECEIVED,
                Map.of("role", "user", "content", userMessage), conversationId, agentId);
    }

    /** The user message row's {@code metadata}: the extras' metadata plus {@code modelInput} when it differs. */
    private JsonNode userMessageMetadata(TurnExtras extras) {
        if (extras.messageMetadata() == null && extras.modelText() == null) {
            return null;
        }
        ObjectNode metadata = extras.messageMetadata() instanceof ObjectNode object
                ? object.deepCopy()
                : objectMapper.createObjectNode();
        if (extras.modelText() != null) {
            metadata.put("modelInput", extras.modelText());
        }
        return metadata;
    }

    /**
     * Persists retrieved RAG content ({@code TokenStream#onRetrieved}) as a {@code RETRIEVAL} trace
     * span. Previously this content was simply discarded; per langchain4j's {@code ai-services} docs,
     * retrieved sources are metadata worth capturing (mirroring what {@code Result#sources()} would
     * expose for the non-streaming return-type convention). Runs off the LLM client's streaming
     * callback thread — see {@link TurnStreamObserver}.
     */
    void recordRetrieval(UUID conversationId, UUID agentId, UUID llmTraceId, List<Content> contents) {
        if (contents == null || contents.isEmpty()) {
            return;
        }
        // text + metadata + vector score + rerank score — see RetrievalSourcePayload.
        List<Map<String, Object>> sources = contents.stream()
                .map(RetrievalSourcePayload::of)
                .toList();
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("sources", sources);
        Boolean weakHit = RetrievalSourcePayload.weakHit(contents);
        if (weakHit != null) {
            output.put("weakHit", weakHit); // docs/retrieval.md: best normalised relevance < 0.5
        }
        Mono.fromRunnable(() -> {
                    AgentExecutionTraceEntity retrievalTrace = AgentExecutionTraceEntity.builder()
                            .conversationId(conversationId)
                            .agentId(agentId)
                            .parentTraceId(llmTraceId)
                            .spanType(SpanType.RETRIEVAL)
                            .output(objectMapper.valueToTree(output))
                            .startedAt(Instant.now())
                            .build();
                    agentExecutionTraceRepository.save(retrievalTrace);
                })
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe();
    }

    /** A finished tool call's (or delegation's) {@code TOOL_CALL}/{@code DELEGATION} trace span. */
    void saveToolSpan(UUID conversationId, UUID agentId, UUID llmTraceId, boolean isDelegation, String toolName,
                      String arguments, String result, Integer latencyMs, Instant startedAt) {
        AgentExecutionTraceEntity spanTrace = AgentExecutionTraceEntity.builder()
                .conversationId(conversationId)
                .agentId(agentId)
                .parentTraceId(llmTraceId)
                .spanType(isDelegation ? SpanType.DELEGATION : SpanType.TOOL_CALL)
                .input(objectMapper.valueToTree(Map.of(
                        "name", toolName,
                        "arguments", arguments)))
                .output(objectMapper.valueToTree(Map.of(
                        "result", result)))
                .latencyMs(latencyMs)
                .startedAt(startedAt)
                .build();
        agentExecutionTraceRepository.save(spanTrace);
    }

    /** The hop's assistant message (attributed to its agent) and its LLM_CALL trace output. */
    void persistHop(UUID conversationId, Set<UUID> turnMessageIds, Agent agent, UUID llmTraceId, Instant startedAt,
                    ChatResponse response, String text) {
        if (!text.isBlank()) {
            ObjectNode metadata = objectMapper.createObjectNode();
            metadata.set("agent", objectMapper.valueToTree(ChatContextLookup.agentRefMap(agent)));
            ConversationMessageEntity saved = conversationMessageRepository.save(ConversationMessageEntity.builder()
                    .conversationId(conversationId)
                    .role("assistant")
                    .content(text)
                    .metadata(metadata)
                    .createdAt(Instant.now())
                    .build());
            if (saved != null && saved.getId() != null) {
                turnMessageIds.add(saved.getId());
            }
        }
        int latencyMs = (int) Duration.between(startedAt, Instant.now()).toMillis();
        String finalText = text;
        agentExecutionTraceRepository.findById(llmTraceId).ifPresent(trace -> {
            trace.setOutput(objectMapper.valueToTree(llmCallOutput(response, finalText)));
            trace.setLatencyMs(latencyMs);
            if (response != null && response.tokenUsage() != null) {
                trace.setTokensIn(response.tokenUsage().inputTokenCount());
                trace.setTokensOut(response.tokenUsage().outputTokenCount());
            }
            agentExecutionTraceRepository.save(trace);
        });
    }

    /**
     * The {@code LLM_CALL} row's output: {@code response}, {@code finishReason} and, when the
     * provider reported prompt-cache counts for the turn (summed over its model calls),
     * {@code promptCache: {cacheReadTokens, cacheWriteTokens}} (see docs/prompt-caching.md).
     */
    static Map<String, Object> llmCallOutput(ChatResponse response, String text) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("response", text);
        output.put("finishReason", response != null && response.finishReason() != null
                ? response.finishReason().name() : "UNKNOWN");
        PromptCacheUsage cache = PromptCacheUsage.from(response == null ? null : response.tokenUsage());
        if (cache.present()) {
            output.put("promptCache", cache.asMap());
        }
        return output;
    }

    /** The hop-cap fallback reply, saved as {@code agent}'s message with {@code metadata.source=hop_cap_fallback}. */
    void saveHopCapFallback(UUID conversationId, Agent agent, String text) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.set("agent", objectMapper.valueToTree(ChatContextLookup.agentRefMap(agent)));
        metadata.put("source", "hop_cap_fallback");
        conversationMessageRepository.save(ConversationMessageEntity.builder()
                .conversationId(conversationId)
                .role("assistant")
                .content(text)
                .metadata(metadata)
                .createdAt(Instant.now())
                .build());
    }

    /** The {@code AGENT_TRANSFER}/{@code AGENT_RETURN} trace row of a routing event ({@code hopCap}: the cap marker or null). */
    void saveRoutingEvent(UUID conversationId, AgentRouter.RoutingEvent event, UUID llmTraceId,
                          Map<String, Object> hopCap) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fromAgentId", event.fromAgentId() == null ? null : event.fromAgentId().toString());
        payload.put("toAgentId", event.toAgentId() == null ? null : event.toAgentId().toString());
        payload.put("reason", event.reason());
        payload.put("capped", event.capped());
        payload.put("oneShot", event.oneShot());
        if (hopCap != null) {
            payload.put("hopCapReached", hopCap);
        }
        JsonNode node = objectMapper.valueToTree(payload);
        agentExecutionTraceRepository.save(AgentExecutionTraceEntity.builder()
                .conversationId(conversationId)
                .agentId(event.fromAgentId())
                .parentTraceId(llmTraceId)
                .spanType(event.kind() == AgentRouter.RoutingEvent.Kind.TRANSFER ? SpanType.AGENT_TRANSFER : SpanType.AGENT_RETURN)
                .input(node)
                .output(node)
                .startedAt(Instant.now())
                .build());
    }

    /** Records a turn-level error onto the {@code LLM_CALL} trace row (see {@link #persistHop}), then ERRORED. */
    void persistTurnError(UUID conversationId, UUID llmTraceId, Throwable error) {
        recordLlmCallError(llmTraceId, error);
        // Turn-state transition 5/5: ERRORED for a turn that ultimately fails.
        updateConversationState(conversationId, ConversationTurnState.ERRORED);
    }

    /**
     * After the last hop: {@code conversation.response} audit, {@code message.sent} webhook, IDLE and
     * {@code end_conversation} (the caller then emits {@code message.done}).
     */
    void completeTurn(UUID conversationId, UUID agentId, String text, EnvironmentContext environmentContext) {
        EnvironmentScope scope = environmentContext.scope();
        auditService.record(ActorType.AGENT, agentId.toString(), "conversation.response",
                "conversation", conversationId, null, null, null, null,
                scope.orgId(), scope.projectId(), scope.environmentId());
        webhookDeliveryService.deliver(
                scope.environmentId(), environmentContext.alias(), WebhookEventType.MESSAGE_SENT,
                Map.of("role", "assistant", "content", text), conversationId, agentId);
        // Turn-state transition 4/5: back to IDLE — a finished turn folds back into IDLE rather than
        // a separate COMPLETED state (see ConversationTurnState's javadoc).
        updateConversationState(conversationId, ConversationTurnState.IDLE);
        honourEndConversation(conversationId);
    }

    /**
     * Writes {@code conversations.current_state} — see {@link ConversationTurnState}'s javadoc for
     * the full state table and the comments at each of the five call sites ({@link HopLoopRunner},
     * {@link TurnStreamObserver}, this class). Re-fetches the row (rather than mutating an
     * already-held {@link ConversationEntity} reference) since several call sites run well after the
     * turn's original entity fetch, on a {@code boundedElastic} thread — matching the existing
     * trace-persistence idiom of always writing off a fresh repository read rather than threading a
     * stale in-memory reference across callback boundaries.
     */
    void updateConversationState(UUID conversationId, ConversationTurnState newState) {
        conversationRepository.findById(conversationId).ifPresent(c -> {
            c.setCurrentState(newState);
            conversationRepository.save(c);
        });
    }

    /**
     * {@code end_conversation} (reserved state key, docs/functions.md): when a tool (or anything else
     * writing state) left it truthy, the conversation is ended through {@code ConversationLifecycleService}
     * once the turn's reply is saved — status ENDED, {@code conversation.ended} webhook and
     * {@code transcript.ended} functions. Never fails the turn.
     */
    void honourEndConversation(UUID conversationId) {
        try {
            JsonNode flag = conversationStateRepository
                    .findById(new ConversationStateId(conversationId, END_CONVERSATION_STATE_KEY))
                    .map(ConversationStateEntity::getValue)
                    .orElse(null);
            if (!isTruthy(flag) || lifecycleService == null) {
                return;
            }
            ConversationLifecycleService lifecycle = lifecycleService.getIfAvailable();
            if (lifecycle != null) {
                lifecycle.end(conversationId, END_CONVERSATION_STATE_KEY, "runtime:" + END_CONVERSATION_STATE_KEY);
            }
        } catch (RuntimeException e) {
            log.warn("Could not honour end_conversation for conversation {}: {}", conversationId, e.toString());
        }
    }

    /** {@code true}, a non-zero number, or a string other than ""/"false"/"0"/"no"/"off". */
    static boolean isTruthy(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return false;
        }
        if (value.isBoolean()) {
            return value.booleanValue();
        }
        if (value.isNumber()) {
            return value.doubleValue() != 0;
        }
        if (value.isTextual()) {
            String text = value.asText().trim().toLowerCase(Locale.ROOT);
            return !text.isEmpty() && !Set.of("false", "0", "no", "off").contains(text);
        }
        return false;
    }
}
