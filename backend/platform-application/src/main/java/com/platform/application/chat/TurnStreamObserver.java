package com.platform.application.chat;

import com.platform.application.handoff.HandoffToolProvider;
import com.platform.application.handoff.HumanHandoffService;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.domain.Agent;
import com.platform.langchain4j.assembly.ChatCallbacks;
import com.platform.langchain4j.routing.TurnRouting;
import com.platform.persistence.jpa.entity.ConversationTurnState;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;

/**
 * Observes one hop's {@code TokenStream} (as {@link ChatCallbacks}) and forwards it into the turn's
 * {@link ChatEvent} sink: tokens, tool/delegation start and end, handoff requests; persists tool
 * spans and retrieval through {@link TurnPersistence}; and hands the completed response (or the
 * final error) back to the hop loop ({@link HopLoopRunner}).
 *
 * <ul>
 *   <li>Trace granularity: {@code TokenStream} on langchain4j 1.20.0 exposes a genuine
 *       {@code beforeToolExecution(Consumer<BeforeToolExecution>)} pre-execution hook (this did
 *       not exist on the 1.0.0-beta4 line this module was originally built against), so
 *       {@link ChatEvent.ToolCallStartEvent}/{@code DelegationStartEvent} are emitted at
 *       actual call start — correlated via a locally-generated id with the matching
 *       {@link ChatEvent.ToolCallEndEvent} emitted from {@code onToolExecuted} — and the
 *       {@code TOOL_CALL}/{@code DELEGATION} trace row's {@code startedAt}/{@code latencyMs} are
 *       populated from that real start time and {@code ToolExecution#duration()} instead of being
 *       approximated at completion time.
 *   <li>Per langchain4j's {@code response-streaming} guidance ("do not block or do heavy work in
 *       a streaming callback — offload it to your own executor"), the blocking JDBC/audit work
 *       inside these callbacks (trace rows, the persisted assistant message, the audit record) is
 *       dispatched onto {@code Schedulers.boundedElastic()} rather than run directly on the LLM
 *       client's streaming callback thread; ordering into the SSE {@code Flux} is preserved by only
 *       emitting {@code DoneEvent}/{@code ErrorEvent} once that offloaded work finishes.
 * </ul>
 */
final class TurnStreamObserver implements ChatCallbacks {

    private static final Logger log = LoggerFactory.getLogger(TurnStreamObserver.class);

    static final String DELEGATION_TOOL_PREFIX = "delegate_to_";

    /** The hop this observer streams: who runs it, its {@code LLM_CALL} trace and its 1-based number. */
    record Hop(UUID conversationId, UUID agentId, Agent agent, UUID llmTraceId, int hopNumber,
               EnvironmentContext environmentContext) {
    }

    /** Runs on {@code boundedElastic} once the hop's stream completed (persist, then route). */
    @FunctionalInterface
    interface Completion {
        void onComplete(ChatResponse response, StringBuilder hopText);
    }

    /**
     * Correlates a {@code beforeToolExecution} call with the later {@code onToolExecuted} call for
     * the same tool invocation (langchain4j fires the request-carrying object unchanged between the
     * two, so it's usable as a map key) — gives {@link ChatEvent.ToolCallStartEvent}/
     * {@link ChatEvent.ToolCallEndEvent} a shared id, and lets the persisted trace span record the
     * tool call's real start time rather than approximating it at completion time.
     */
    private record PendingToolCall(String id, Instant startedAt) {
    }

    private final Hop hop;
    private final FluxSink<ChatEvent> sink;
    private final TurnPersistence persistence;
    private final WebhookDeliveryService webhookDeliveryService;
    /** Nullable: no human-handoff support wired. */
    private final HumanHandoffService humanHandoffService;
    /** The turn's current hop count (for the failure log line). */
    private final IntSupplier turnHops;
    private final Completion completion;
    private final StringBuilder hopText = new StringBuilder();
    private final Map<ToolExecutionRequest, PendingToolCall> pendingToolCalls = new ConcurrentHashMap<>();

    TurnStreamObserver(Hop hop, FluxSink<ChatEvent> sink, TurnPersistence persistence,
                       WebhookDeliveryService webhookDeliveryService, HumanHandoffService humanHandoffService,
                       IntSupplier turnHops, Completion completion) {
        this.hop = hop;
        this.sink = sink;
        this.persistence = persistence;
        this.webhookDeliveryService = webhookDeliveryService;
        this.humanHandoffService = humanHandoffService;
        this.turnHops = turnHops;
        this.completion = completion;
    }

    @Override
    public void onPartialResponse(String token) {
        hopText.append(token);
        sink.next(new ChatEvent.TokenEvent(token));
    }

    @Override
    public void onRetrieved(List<Content> contents) {
        persistence.recordRetrieval(hop.conversationId(), hop.agentId(), hop.llmTraceId(), contents);
    }

    @Override
    public void beforeToolExecution(BeforeToolExecution before) {
        ToolExecutionRequest toolRequest = before.request();
        if (TurnRouting.isRoutingTool(toolRequest.name())) {
            return; // surfaced as agent_transfer / agent_return instead
        }
        String toolCallId = UUID.randomUUID().toString();
        pendingToolCalls.put(toolRequest, new PendingToolCall(toolCallId, Instant.now()));

        boolean isDelegation = toolRequest.name().startsWith(DELEGATION_TOOL_PREFIX);

        // Turn-state transition 2/5: DELEGATING for a delegate_to_* call, else
        // WAITING_ON_TOOL — offloaded onto boundedElastic, same idiom as the
        // TOOL_CALL/DELEGATION trace-span write in onToolExecuted below.
        ConversationTurnState nextState =
                isDelegation ? ConversationTurnState.DELEGATING : ConversationTurnState.WAITING_ON_TOOL;
        Mono.fromRunnable(() -> persistence.updateConversationState(hop.conversationId(), nextState))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe();

        if (isDelegation) {
            sink.next(new ChatEvent.DelegationStartEvent(
                    toolRequest.name().substring(DELEGATION_TOOL_PREFIX.length())));
        }
        sink.next(new ChatEvent.ToolCallStartEvent(
                toolCallId, toolRequest.name(), toolRequest.arguments()));
    }

    @Override
    public void onToolExecuted(ToolExecution toolExecution) {
        String toolName = toolExecution.request().name();
        if (TurnRouting.isRoutingTool(toolName)) {
            return;
        }
        UUID conversationId = hop.conversationId();
        // beforeToolExecution above always runs first for the same request, but fall
        // back to a fresh id/now() rather than NPE if a future langchain4j version
        // ever fires onToolExecuted without a matching prior beforeToolExecution.
        PendingToolCall pending = pendingToolCalls.remove(toolExecution.request());
        String toolCallId = pending != null ? pending.id() : UUID.randomUUID().toString();
        Instant toolStartedAt = pending != null ? pending.startedAt() : Instant.now();
        boolean isDelegation = toolName.startsWith(DELEGATION_TOOL_PREFIX);
        if (humanHandoffService != null && HandoffToolProvider.TOOL_NAME.equals(toolName)) {
            Map<String, Object> handoffData = new HashMap<>();
            humanHandoffService.current(conversationId).ifPresent(h -> {
                handoffData.put("handoffId", h.id().toString());
                handoffData.put("status", h.status());
            });
            sink.next(new ChatEvent.HandoffEvent("requested", handoffData));
        }

        Integer toolLatencyMs = toolExecution.duration() != null
                ? (int) toolExecution.duration().toMillis()
                : null;
        long reportedLatencyMs = toolLatencyMs != null
                ? toolLatencyMs
                : Duration.between(toolStartedAt, Instant.now()).toMillis();
        sink.next(new ChatEvent.ToolCallEndEvent(toolCallId, toolExecution.result(), reportedLatencyMs));
        Mono.fromRunnable(() -> {
                    persistence.saveToolSpan(conversationId, hop.agentId(), hop.llmTraceId(), isDelegation, toolName,
                            toolExecution.request().arguments(), toolExecution.result(), toolLatencyMs, toolStartedAt);
                    // Turn-state transition 3/5: RUNNING again once the tool call
                    // (or delegation) returns and the model resumes.
                    persistence.updateConversationState(conversationId, ConversationTurnState.RUNNING);
                })
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe();

        if (!isDelegation) {
            Map<String, Object> toolCallData = new HashMap<>();
            toolCallData.put("toolName", toolName);
            toolCallData.put("arguments", toolExecution.request().arguments());
            toolCallData.put("result", toolExecution.result());
            EnvironmentContext environmentContext = hop.environmentContext();
            webhookDeliveryService.deliver(
                    environmentContext.scope().environmentId(), environmentContext.alias(), WebhookEventType.TOOL_CALLED,
                    toolCallData, conversationId, hop.agentId());
        }
    }

    @Override
    public void onCompleteResponse(ChatResponse response) {
        Mono.fromRunnable(() -> completion.onComplete(response, hopText))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(unused -> { }, this::failAfterHop);
    }

    private void failAfterHop(Throwable error) {
        log.error("Agent hop {} of conversation {} failed after completion", turnHops.getAsInt(), hop.conversationId(), error);
        sink.next(new ChatEvent.ErrorEvent(String.valueOf(error.getMessage()),
                ChatContextLookup.agentRefMap(hop.agent()), hop.hopNumber()));
        sink.complete();
    }

    @Override
    public void onFinalError(Throwable error) {
        Mono.fromRunnable(() -> persistence.persistTurnError(hop.conversationId(), hop.llmTraceId(), error))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(
                        unused -> { },
                        // `sink.complete()`, not `sink.error(error)` — see HopLoopRunner.streamTurn's
                        // catch block for why.
                        persistFailure -> {
                            sink.next(new ChatEvent.ErrorEvent(String.valueOf(error.getMessage()),
                                    ChatContextLookup.agentRefMap(hop.agent()), hop.hopNumber()));
                            sink.complete();
                        },
                        () -> {
                            sink.next(new ChatEvent.ErrorEvent(String.valueOf(error.getMessage()),
                                    ChatContextLookup.agentRefMap(hop.agent()), hop.hopNumber()));
                            sink.complete();
                        });
    }
}
