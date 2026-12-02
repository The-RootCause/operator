package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.chat.routing.ActiveAgentService;
import com.platform.application.chat.routing.AgentRouter;
import com.platform.application.config.ChatProperties;
import com.platform.application.function.FunctionHookService;
import com.platform.application.handoff.HumanHandoffService;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.domain.Agent;
import com.platform.langchain4j.ExecutionContext;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.observability.AgentInvocationSpanRegistry;
import com.platform.langchain4j.prompt.PromptLayer;
import com.platform.langchain4j.prompt.PromptSection;
import com.platform.langchain4j.routing.TurnRouting;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationTurnState;
import com.platform.persistence.jpa.repository.ConversationRepository;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs streamed turns (docs/agent-routing.md): one turn = a loop of agent hops. {@link AgentRouter}
 * (pure) decides what follows each hop; this class runs the hops — persists the user message, fires
 * {@code turn.started}, assembles each hop ({@link TurnContextAssembler}), calls the model through
 * {@link ModelFallbackRetryExecutor} with a {@link TurnStreamObserver}, applies transfers/returns to
 * the active agent stack, enforces the hop cap ({@code platform.chat.max-agent-hops}) and its
 * fallback reply, and finishes the turn.
 */
@Component
public class HopLoopRunner {

    private static final Logger log = LoggerFactory.getLogger(HopLoopRunner.class);

    /** Neutral reply when the hop cap ends a turn in which no hop produced text (docs/agent-routing.md). */
    static final String DEFAULT_HOP_CAP_FALLBACK_MESSAGE =
            "Sorry, I couldn't complete that just now. Could you rephrase or try again?";

    private final ConversationRepository conversationRepository;
    private final ChatContextLookup lookup;
    private final TurnContextAssembler assembler;
    private final TurnPersistence persistence;
    private final ModelFallbackRetryExecutor modelFallbackRetryExecutor;
    private final WebhookDeliveryService webhookDeliveryService;
    private final ObjectMapper objectMapper;
    /** Optional: the conversation's active agent stack (absent = always the root agent). */
    private final ObjectProvider<ActiveAgentService> activeAgentService;
    /** Optional: pauses the AI and relays user messages while a human handoff is live. */
    private final ObjectProvider<HumanHandoffService> humanHandoffService;
    /** Optional: OpenInference {@code user.id} on the turn's root span. */
    private final ObjectProvider<AgentInvocationSpanRegistry> agentInvocationSpanRegistry;
    private final AgentRouter agentRouter;
    private final String hopCapFallbackMessage;

    /**
     * @param chatProperties {@code platform.chat.*}: the hop cap and the platform-wide hop-cap fallback reply
     */
    public HopLoopRunner(ConversationRepository conversationRepository, ChatContextLookup lookup,
                         TurnContextAssembler assembler, TurnPersistence persistence,
                         ModelFallbackRetryExecutor modelFallbackRetryExecutor,
                         WebhookDeliveryService webhookDeliveryService, ObjectMapper objectMapper,
                         ObjectProvider<ActiveAgentService> activeAgentService,
                         ObjectProvider<HumanHandoffService> humanHandoffService,
                         ObjectProvider<AgentInvocationSpanRegistry> agentInvocationSpanRegistry,
                         ChatProperties chatProperties) {
        this.conversationRepository = conversationRepository;
        this.lookup = lookup;
        this.assembler = assembler;
        this.persistence = persistence;
        this.modelFallbackRetryExecutor = modelFallbackRetryExecutor;
        this.webhookDeliveryService = webhookDeliveryService;
        this.objectMapper = objectMapper;
        this.activeAgentService = activeAgentService;
        this.humanHandoffService = humanHandoffService;
        this.agentInvocationSpanRegistry = agentInvocationSpanRegistry;
        this.agentRouter = new AgentRouter(chatProperties.maxAgentHops());
        String hopCapFallbackMessage = chatProperties.hopCapFallbackMessage();
        this.hopCapFallbackMessage = hopCapFallbackMessage == null || hopCapFallbackMessage.isBlank()
                ? DEFAULT_HOP_CAP_FALLBACK_MESSAGE : hopCapFallbackMessage;
    }

    private ActiveAgentService activeAgents() {
        return activeAgentService == null ? null : activeAgentService.getIfAvailable();
    }

    private HumanHandoffService humanHandoffs() {
        return humanHandoffService == null ? null : humanHandoffService.getIfAvailable();
    }

    /** See {@link ChatExecutionService#streamTurn(UUID, String, TurnExtras)}. */
    Flux<ChatEvent> streamTurn(UUID conversationId, String userMessage, TurnExtras extras) {
        TurnExtras turnExtras = extras == null ? TurnExtras.NONE : extras;
        return Flux.create(sink -> {
            TurnRun[] started = new TurnRun[1];
            try {
                // An ended conversation (POST /api/v1/conversations/{id}/end, V4 session end) takes
                // no new turns; the client starts a new conversation instead.
                if (conversationRepository.findById(conversationId)
                        .map(c -> "ENDED".equalsIgnoreCase(c.getStatus())).orElse(false)) {
                    sink.next(new ChatEvent.ErrorEvent("This conversation has ended; start a new conversation."));
                    sink.complete();
                    return;
                }
                // Human handoff: while a human agent owns the conversation the AI does not answer;
                // the user's message is relayed to the handoff service instead (HumanHandoffService).
                HumanHandoffService handoffs = humanHandoffs();
                if (handoffs != null && handoffs.isHandedOver(conversationId)) {
                    List<Map<String, Object>> traces = handoffs.relayFromNativeChat(conversationId, userMessage);
                    sink.next(new ChatEvent.HandoffEvent("relayed", Map.of("traces", traces)));
                    sink.next(new ChatEvent.DoneEvent(""));
                    sink.complete();
                    return;
                }
                ConversationEntity conversation = conversationRepository.findById(conversationId)
                        .orElseThrow(() -> new IllegalArgumentException("Conversation not found: " + conversationId));
                EnvironmentContext environmentContext = lookup.environmentContextFor(conversation.getEnvironmentId());
                // Agent routing (docs/agent-routing.md): the turn starts with the conversation's ACTIVE
                // agent (top of active_agent_stack, else the root agent) and runs as a loop of hops.
                ActiveAgentService activeAgents = activeAgents();
                List<AgentRouter.StackEntry> stack = activeAgents != null
                        ? activeAgents.stack(conversation) : List.of();
                TurnRun run = new TurnRun(conversation, userMessage, turnExtras, environmentContext, sink, stack);
                started[0] = run;
                UUID activeAgentId = AgentRouter.activeAgent(stack, conversation.getAgentId());
                JsonNode stickyInput = stack.isEmpty() || stack.get(stack.size() - 1).reason() == null ? null
                        : objectMapper.createObjectNode().put("reason", stack.get(stack.size() - 1).reason());
                run.startHop(activeAgentId, List.of(), stickyInput);
            } catch (Exception e) {
                // Emit the SSE `error` event (same shape `onFinalError` sends for an
                // async-phase failure) rather than terminating the Flux with `sink.error(e)`.
                // Why: `ConversationController.stream` returns this Flux directly as an
                // authenticated Spring MVC SSE response body — when the Flux terminates via a
                // reactive error signal mid-stream, Spring MVC's async error-dispatch machinery
                // re-runs the security filter chain against the forwarded error request, which
                // has no request-scoped auth context and gets rejected with
                // `AuthorizationDeniedException`; rendering *that* rejection's error body then
                // itself fails (an unrelated Jackson `JsonObjectSchema` serialization gap). The
                // net effect: the client's SSE connection never receives a final chunk and hangs
                // indefinitely instead of seeing the `error` event and a clean close — reproduced
                // live via a real Azure `DeploymentNotFound` transient failure exhausting the
                // model-fallback chain. `sink.complete()` (a normal Flux completion, exactly like
                // the success path's `DoneEvent`/`sink.complete()`) sidesteps that whole
                // broken path entirely; the client already has everything it needs from the
                // `error` event's `message` field.
                TurnRun failed = started[0];
                sink.next(failed == null || failed.lastAgentId == null
                        ? new ChatEvent.ErrorEvent(String.valueOf(e.getMessage()))
                        : new ChatEvent.ErrorEvent(String.valueOf(e.getMessage()),
                                ChatContextLookup.agentRefMap(lookup.loadAgent(failed.lastAgentId)), failed.hops));
                sink.complete();
            }
        });
    }

    /**
     * The hop-cap fallback reply: the last hop's agent's {@code runtime.routing.hopCapFallbackMessage},
     * else the root agent's, else {@code platform.chat.hop-cap-fallback-message}.
     */
    String hopCapFallbackFor(Agent lastHopAgent, Agent rootAgent) {
        for (Agent candidate : new Agent[] {lastHopAgent, rootAgent}) {
            if (candidate != null) {
                String own = AgentRuntimeOptions.lenient(candidate.runtime()).hopCapFallbackMessage();
                if (own != null && !own.isBlank()) {
                    return own;
                }
            }
        }
        return hopCapFallbackMessage;
    }

    /**
     * One streamed turn. Each hop runs one agent against the same user message: the conversation's active
     * agent first, then whoever a {@code transfer_to_<slug>} / {@code return_to_caller} hands to, up to
     * {@link AgentRouter#maxHops()} hops. Every hop has its own {@code LLM_CALL} trace (attributed to its
     * agent) and, when it produced text, its own assistant message ({@code metadata.agent}); the turn's
     * reply ({@code message.done}) is the hops' texts joined by a blank line, so a preface written before
     * a transfer is kept.
     */
    private final class TurnRun {
        private final UUID conversationId;
        private final ConversationEntity conversation;
        private final UUID rootAgentId;
        private final String userMessage;
        private final String modelInput;
        private final TurnExtras extras;
        private final EnvironmentContext environmentContext;
        private final FluxSink<ChatEvent> sink;
        private List<AgentRouter.StackEntry> stack;
        private int hops;
        private UUID lastAgentId;
        private final List<String> parts = new ArrayList<>();
        private final Set<UUID> turnMessageIds = ConcurrentHashMap.newKeySet();

        TurnRun(ConversationEntity conversation, String userMessage, TurnExtras extras, EnvironmentContext environmentContext,
                FluxSink<ChatEvent> sink, List<AgentRouter.StackEntry> stack) {
            this.conversation = conversation;
            this.conversationId = conversation.getId();
            this.rootAgentId = conversation.getAgentId();
            this.userMessage = userMessage;
            this.extras = extras;
            this.modelInput = extras.modelText() != null ? extras.modelText() : userMessage;
            this.environmentContext = environmentContext;
            this.sink = sink;
            this.stack = List.copyOf(stack);
        }

        /** Starts one hop for {@code agentId}. Throws only for the first hop (the caller emits the error). */
        void startHop(UUID agentId, List<PromptSection> sections, JsonNode promptInput) {
            boolean firstHop = hops == 0;
            hops++;
            lastAgentId = agentId;

            AgentExecutionTraceEntity llmTrace = persistence.startLlmCall(conversationId, agentId, userMessage);
            UUID llmTraceId = llmTrace.getId();
            Instant startedAt = llmTrace.getStartedAt() != null ? llmTrace.getStartedAt() : Instant.now();

            // Caller input + this turn's trace id (see ExecutionContext), plus the prompt layers of the
            // agents above this one on the transfer chain (shared instructions / guardrails inherit).
            ExecutionContext rootContext = new ExecutionContext(Map.of("message", TextNode.valueOf(userMessage)))
                    .withRootTraceId(llmTraceId)
                    .withAncestorLayers(ancestorLayers(agentId));
            AtomicReference<AgentRouter.Decision> decision = new AtomicReference<>();
            UUID callerId = AgentRouter.callerOf(stack, rootAgentId);
            Agent caller = callerId == null || !callerId.equals(callerForActive(agentId)) ? null : lookup.loadAgent(callerId);
            TurnRouting routing = new TurnRouting(d -> decision.compareAndSet(null, toRouterDecision(d)),
                    caller, promptInput, sections);
            // Assembled before the user message is persisted (first hop), and with this turn's own rows
            // excluded (later hops), so the memory never doubles the user message.
            AssemblyRequest assemblyRequest;
            try {
                assemblyRequest = assembler.buildHopRequest(agentId, rootContext, conversationId, routing,
                        Set.copyOf(turnMessageIds));
            } catch (RuntimeException e) {
                // Attributed to this hop's agent: the error lands on its own LLM_CALL row (timeline).
                persistence.recordLlmCallError(llmTraceId, e);
                throw e;
            }
            Agent agent = assemblyRequest.agent();
            final int hopNumber = hops;

            if (firstHop) {
                persistence.recordUserMessage(conversation, userMessage, extras, environmentContext, agentId,
                        turnMessageIds);
                // turn.started functions: once per user turn (first hop only), before the model call;
                // their {variables} are in state when the executor assembles the agent. Fail open.
                FunctionHookService hooks = lookup.functionHooks();
                if (hooks != null) {
                    hooks.onTurnStarted(conversationId);
                }
            }
            sink.next(new ChatEvent.AgentEvent("active", Map.of("agent", ChatContextLookup.agentRefMap(agent), "hop", hops)));

            // Turn-state transition 1/5: RUNNING, right before the model call — see
            // ConversationTurnState's javadoc for the full five-site transition table.
            persistence.updateConversationState(conversationId, ConversationTurnState.RUNNING);

            TurnStreamObserver callbacks = new TurnStreamObserver(
                    new TurnStreamObserver.Hop(conversationId, agentId, agent, llmTraceId, hopNumber, environmentContext),
                    sink, persistence, webhookDeliveryService, humanHandoffs(), () -> hops,
                    (response, hopText) -> finishHop(agent, llmTraceId, startedAt, response, hopText, decision.get()));
            AgentInvocationSpanRegistry spans = agentInvocationSpanRegistry == null
                    ? null : agentInvocationSpanRegistry.getIfAvailable();
            if (spans != null) {
                // OpenInference user.id on this turn's root span (see AgentInvocationStartedListener).
                spans.setConversationUser(conversationId, conversation.getPrincipalId());
            }
            if (assemblyRequest.isDirectTool()) {
                // runtime.directTool: a scripted model, no model config to retry or fall back from.
                modelFallbackRetryExecutor.chatSingle(assemblyRequest, modelInput, extras.contents(), callbacks);
            } else if (extras.contents().isEmpty()) {
                modelFallbackRetryExecutor.chat(assemblyRequest, modelInput, callbacks);
            } else {
                modelFallbackRetryExecutor.chat(assemblyRequest, modelInput, extras.contents(), callbacks);
            }
        }

        /** The agent {@code return_to_caller} would return to when {@code agentId} is the active agent. */
        private UUID callerForActive(UUID agentId) {
            UUID active = AgentRouter.activeAgent(stack, rootAgentId);
            return agentId.equals(active) ? AgentRouter.callerOf(stack, rootAgentId) : null;
        }

        /** Prompt layers of every agent below {@code agentId} on the chain (root first). */
        private List<PromptLayer> ancestorLayers(UUID agentId) {
            List<UUID> chain = AgentRouter.chain(stack, rootAgentId);
            int index = chain.lastIndexOf(agentId);
            List<PromptLayer> layers = new ArrayList<>();
            for (int i = 0; i < (index < 0 ? 0 : index); i++) {
                Agent ancestor = lookup.loadAgent(chain.get(i));
                if (ancestor != null) {
                    layers.add(PromptLayer.of(ancestor));
                }
            }
            return layers;
        }

        private AgentRouter.Decision toRouterDecision(TurnRouting.RoutingDecision decision) {
            if (decision instanceof TurnRouting.Transfer transfer) {
                return new AgentRouter.TransferTo(transfer.target().id(), transfer.reason());
            }
            if (decision instanceof TurnRouting.Return ret) {
                return new AgentRouter.ReturnToCaller(ret.reason());
            }
            return null;
        }

        /** Runs on boundedElastic once a hop's stream completed: persist, then route (next hop or end). */
        private void finishHop(Agent agent, UUID llmTraceId, Instant startedAt, ChatResponse response,
                               StringBuilder hopText, AgentRouter.Decision decision) {
            String text = hopText.toString();
            if (text.isBlank() && response != null && response.aiMessage() != null
                    && response.aiMessage().text() != null && !response.aiMessage().text().isBlank()) {
                // A preface that never streamed (e.g. buffered by an output guardrail before an
                // immediate-return routing tool) still belongs to the reply.
                text = response.aiMessage().text();
                sink.next(new ChatEvent.TokenEvent(text));
            }
            persistence.persistHop(conversationId, turnMessageIds, agent, llmTraceId, startedAt, response, text);
            if (!text.isBlank()) {
                parts.add(text);
            }

            boolean directTool = AgentRuntimeOptions.lenient(agent.runtime()).isDirectTool();
            AgentRouter.HopOutcome outcome = agentRouter.afterHop(stack, rootAgentId, agent.id(), directTool, decision,
                    hops, Instant.now());
            if (!outcome.stack().equals(stack)) {
                stack = outcome.stack();
                ActiveAgentService activeAgents = activeAgents();
                if (activeAgents != null) {
                    activeAgents.write(conversationId, stack);
                }
            }
            // Hop cap: the last allowed hop asked for a transfer/return that can't run this turn.
            boolean capReached = outcome.endsTurn() && outcome.event() != null && outcome.event().capped();
            boolean fallback = capReached && parts.isEmpty();
            if (outcome.event() != null) {
                recordRoutingEvent(outcome.event(), llmTraceId, capReached ? hopCapMarker(agent, fallback) : null);
            }
            if (outcome.endsTurn()) {
                if (capReached) {
                    finishCappedTurn(agent, fallback);
                    return;
                }
                finishTurn();
                return;
            }
            AgentRouter.RoutingEvent event = outcome.event();
            Agent from = agent;
            List<PromptSection> sections = List.of(routingNote(event, from));
            ObjectNode promptInput = objectMapper.createObjectNode();
            if (event.reason() != null) {
                promptInput.put("reason", event.reason());
            }
            if (event.kind() == AgentRouter.RoutingEvent.Kind.RETURN) {
                promptInput.put("returnedFrom", from.slug());
            }
            try {
                startHop(outcome.nextAgentId(), sections, promptInput);
            } catch (RuntimeException e) {
                log.warn("Could not start agent hop {} for conversation {}: {}", hops, conversationId, e.toString());
                persistTurnErrorQuietly();
                sink.next(new ChatEvent.ErrorEvent(String.valueOf(e.getMessage()),
                        ChatContextLookup.agentRefMap(lookup.loadAgent(outcome.nextAgentId())), hops));
                sink.complete();
            }
        }

        private void persistTurnErrorQuietly() {
            try {
                persistence.updateConversationState(conversationId, ConversationTurnState.ERRORED);
            } catch (RuntimeException ignored) {
                // best effort
            }
        }

        /** {@code {hops, maxHops, agent, fallback}}: the {@code hop_cap_reached} marker (trace payload + SSE). */
        private Map<String, Object> hopCapMarker(Agent agent, boolean fallback) {
            Map<String, Object> marker = new LinkedHashMap<>();
            marker.put("hops", hops);
            marker.put("maxHops", agentRouter.maxHops());
            marker.put("agent", ChatContextLookup.agentRefMap(agent));
            marker.put("fallback", fallback);
            return marker;
        }

        /**
         * The hop cap ended the turn with a routing request pending. The user never gets an empty reply:
         * the reply is the last non-empty hop text, else the neutral fallback message
         * ({@code platform.chat.hop-cap-fallback-message}), saved and streamed as the last agent's reply.
         */
        private void finishCappedTurn(Agent agent, boolean fallback) {
            if (fallback) {
                String text = hopCapFallbackFor(agent, lookup.loadAgent(rootAgentId));
                sink.next(new ChatEvent.TokenEvent(text));
                persistence.saveHopCapFallback(conversationId, agent, text);
                parts.add(text);
            } else {
                String last = parts.get(parts.size() - 1);
                parts.clear();
                parts.add(last);
            }
            sink.next(new ChatEvent.AgentEvent("hop_cap_reached", hopCapMarker(agent, fallback)));
            finishTurn();
        }

        private void recordRoutingEvent(AgentRouter.RoutingEvent event, UUID llmTraceId, Map<String, Object> hopCap) {
            persistence.saveRoutingEvent(conversationId, event, llmTraceId, hopCap);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("from", ChatContextLookup.agentRefMap(lookup.loadAgent(event.fromAgentId())));
            data.put("to", ChatContextLookup.agentRefMap(lookup.loadAgent(event.toAgentId())));
            data.put("reason", event.reason() == null ? "" : event.reason());
            data.put("capped", event.capped());
            data.put("oneShot", event.oneShot());
            sink.next(new ChatEvent.AgentEvent(
                    event.kind() == AgentRouter.RoutingEvent.Kind.TRANSFER ? "transfer" : "return", data));
        }

        private PromptSection routingNote(AgentRouter.RoutingEvent event, Agent from) {
            String fromName = from == null ? "another agent" : from.name();
            String reason = event.reason() == null || event.reason().isBlank() ? null : event.reason();
            String text = event.kind() == AgentRouter.RoutingEvent.Kind.TRANSFER
                    ? "## Conversation routing\nThe conversation was transferred to you by " + fromName
                            + (reason == null ? "." : ". Reason: " + reason)
                            + "\nAnswer the user's latest message; the user sees one continuous conversation."
                    : "## Conversation routing\n" + fromName + " handed the conversation back to you"
                            + (reason == null ? "." : ". Summary: " + reason)
                            + "\nContinue with the user's latest message.";
            return new PromptSection("routing", text, true);
        }

        /** After the last hop: audit, webhook, IDLE, end_conversation, then {@code message.done}. */
        private void finishTurn() {
            String text = String.join("\n\n", parts);
            UUID agentId = lastAgentId != null ? lastAgentId : rootAgentId;
            persistence.completeTurn(conversationId, agentId, text, environmentContext);
            sink.next(new ChatEvent.DoneEvent(text));
            sink.complete();
        }
    }
}
