package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.chat.ChatEvent;
import com.platform.application.chat.routing.ActiveAgentService;
import com.platform.application.clock.ClockPin;
import com.platform.application.clock.SystemVariablesService;
import com.platform.application.chat.ChatExecutionService;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.function.FunctionHookService;
import com.platform.application.state.StateShapeObservationService;
import com.platform.application.validation.InvalidFieldException;
import com.platform.application.conversation.ConversationService;
import com.platform.application.conversation.ConversationService.ConversationSummary;
import com.platform.application.conversation.ConversationService.ConversationTimeline;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code POST .../agents/{agentId}/conversations} starts a conversation (inherently agent-specific);
 * {@code GET /api/v1/environments/{envId}/conversations} lists an environment's conversations across
 * every agent in it, filterable by root agent/tool/subagent/time range — see
 * {@link ConversationService#listByEnvironment}. The SSE endpoint streams one turn's
 * events, translated from {@link ChatEvent} into the named SSE events the frontend codes against:
 * {@code token} (raw text payload, not JSON — the hook appends {@code event.data} directly),
 * {@code tool_call.start}/{@code tool_call.end}/{@code delegation.start} (JSON payloads the hook
 * {@code JSON.parse}s), and {@code message.done}.
 *
 * <p><b>Contract gap</b>: the frontend hook's real (non-mock) branch opens the {@code EventSource}
 * with no way to transmit the user's message text over HTTP at all (mock mode fakes the whole
 * exchange client-side; the real branch was evidently left unfinished pending a real backend).
 * Since {@link ChatExecutionService#streamTurn} needs a message to run a turn, and
 * {@code EventSource} only supports plain GET, this endpoint takes it as a {@code message} query
 * parameter — the frontend will need a small follow-up to append {@code ?message=...} to the URL
 * it already builds when it flips off {@code USE_MOCKS}.
 */
@RestController
public class ConversationController {

    private static final int MAX_LIMIT = 1000;

    private final ChatExecutionService chatExecutionService;
    private final ConversationService conversationService;
    private final ObjectMapper objectMapper;
    private final ConversationStateService conversationStateService;
    private final StateShapeObservationService shapeObservations;
    private final SystemVariablesService systemVariablesService;
    private final ActiveAgentService activeAgentService;
    /** Optional: the {@code conversation.started} messages a start returns. */
    private final ObjectProvider<FunctionHookService> functionHookService;

    public ConversationController(
            ChatExecutionService chatExecutionService,
            ConversationService conversationService,
            ObjectMapper objectMapper,
            ConversationStateService conversationStateService,
            StateShapeObservationService shapeObservations,
            SystemVariablesService systemVariablesService,
            ActiveAgentService activeAgentService,
            ObjectProvider<FunctionHookService> functionHookService) {
        this.systemVariablesService = systemVariablesService;
        this.activeAgentService = activeAgentService;
        this.functionHookService = functionHookService;
        this.conversationStateService = conversationStateService;
        this.shapeObservations = shapeObservations;
        this.chatExecutionService = chatExecutionService;
        this.conversationService = conversationService;
        this.objectMapper = objectMapper;
    }

    /**
     * Optional start-request body. {@code state} is an initial {@code {key: jsonValue}} object
     * merged over the environment's declared defaults (see {@link ConversationStateService}'s
     * javadoc for the validation rules: identifier keys, declared types enforced, at most
     * {@value ConversationStateService#MAX_KEYS} keys / {@value ConversationStateService#MAX_BYTES}
     * bytes, {@code null} = no value). A missing body is the same as {@code {}}.
     *
     * <p>{@code clockOverride} (ISO-8601 instant) / {@code clockFrozen} (boolean) pin the
     * conversation's replay clock (the time every {@code system.*} variable reads): with an override
     * the clock starts at it and advances with wall time, unless {@code clockFrozen} is true.
     * Creation-only; 400 {@code field: clockOverride|clockFrozen} when malformed.
     */
    public record StartConversationRequest(JsonNode state, JsonNode clockOverride, JsonNode clockFrozen) {
    }

    /**
     * {@code {id, state, openingMessages}} — {@code state} is the conversation's effective initial
     * state; {@code openingMessages} the assistant messages its {@code conversation.started} functions
     * produced (docs/functions.md "Conversation hooks"), oldest first, possibly empty.
     */
    public record StartConversationResponse(UUID id, JsonNode state, List<OpeningMessage> openingMessages) {
    }

    /** One {@code conversation.started} function message. */
    public record OpeningMessage(UUID id, String content, String functionSlug, Instant createdAt) {
    }

    /** {@code GET}/{@code PATCH /api/v1/conversations/{id}/state} body. */
    public record ConversationStateBody(JsonNode state) {
    }

    public record ConversationStateResponse(UUID conversationId, JsonNode state) {
    }

    @PostMapping("/api/v1/environments/{envId}/agents/{agentId}/conversations")
    public ResponseEntity<StartConversationResponse> start(
            @PathVariable UUID envId, @PathVariable UUID agentId,
            @RequestBody(required = false) StartConversationRequest request, Authentication authentication) {
        ClockPin clockPin = clockPinOf(request);
        Map<String, JsonNode> initialState = conversationStateService.validateForAgent(
                agentId, request == null ? null : request.state(), "state");
        UUID conversationId = chatExecutionService.startConversation(
                agentId, AuthenticatedPrincipals.principalId(authentication), initialState, clockPin);
        shapeObservations.observeForAgent(agentId, initialState, StateShapeObservationService.Source.START);
        return ResponseEntity.ok(startResponse(conversationId));
    }

    /**
     * Oracle-routed conversation start: no agent in the path — resolves (auto-provisioning if
     * necessary) the environment's designated main agent and starts against it. Additive; the
     * explicit-agent {@code POST .../agents/{agentId}/conversations} endpoint above (this
     * platform's internal Chat testing UI) is unchanged and stays the way to test a specific
     * (possibly non-Oracle) agent in isolation. See
     * {@link ChatExecutionService#startConversationForEnvironment}'s javadoc.
     */
    @PostMapping("/api/v1/environments/{envId}/conversations")
    public ResponseEntity<StartConversationResponse> startForEnvironment(
            @PathVariable UUID envId, @RequestBody(required = false) StartConversationRequest request,
            Authentication authentication) {
        ClockPin clockPin = clockPinOf(request);
        Map<String, JsonNode> initialState = conversationStateService.validate(
                envId, request == null ? null : request.state(), "state");
        UUID conversationId = chatExecutionService.startConversationForEnvironment(
                envId, AuthenticatedPrincipals.principalId(authentication), initialState, clockPin);
        shapeObservations.observe(envId, initialState, StateShapeObservationService.Source.START);
        return ResponseEntity.ok(startResponse(conversationId));
    }

    private static ClockPin clockPinOf(StartConversationRequest request) {
        return request == null ? null
                : ClockPin.parse(request.clockOverride(), request.clockFrozen(), "clockOverride", "clockFrozen");
    }

    /**
     * The read-only {@code system.*} variables as they read right now, plus the conversation
     * clock: {@code {"values": {vf_now, vf_date, ...}, "clock": {mode: wall|advancing|frozen,
     * pinned, frozen, override, now, wallNow, createdAt, timezone}}}. Computed fresh per request;
     * never stored.
     */
    @GetMapping("/api/v1/conversations/{id}/system-variables")
    public SystemVariablesService.SystemVariablesView systemVariables(@PathVariable UUID id) {
        return systemVariablesService.view(id);
    }

    private StartConversationResponse startResponse(UUID conversationId) {
        FunctionHookService hooks = functionHookService.getIfAvailable();
        List<OpeningMessage> opening = hooks == null ? List.of()
                : hooks.openingMessages(conversationId).stream()
                        .map(m -> new OpeningMessage(m.id(), m.content(), m.functionSlug(), m.createdAt()))
                        .toList();
        return new StartConversationResponse(conversationId,
                conversationStateService.toJson(conversationStateService.getState(conversationId)), opening);
    }

    /** The conversation's current {@code {{state.*}}} values (key-sorted). */
    @GetMapping("/api/v1/conversations/{id}/state")
    public ConversationStateResponse getState(@PathVariable UUID id) {
        return new ConversationStateResponse(id, conversationStateService.toJson(conversationStateService.getState(id)));
    }

    /**
     * Merge-patch of the conversation's state: each given key is set (same validation as the start
     * body), a {@code null} removes it, unmentioned keys are untouched. Each change lands on the
     * timeline as a {@code STATE_UPDATE} event; the merge is audit-logged as
     * {@code conversation.state.update}. Returns the effective state.
     */
    @PatchMapping("/api/v1/conversations/{id}/state")
    public ConversationStateResponse patchState(
            @PathVariable UUID id, @RequestBody ConversationStateBody body, Authentication authentication) {
        JsonNode state = body == null ? null : body.state();
        if (state == null || state.isNull()) {
            throw new InvalidFieldException("state", "state is required: a JSON object of {key: value}.");
        }
        Map<String, JsonNode> entries = conversationStateService.validateForConversation(id, state, "state");
        Map<String, JsonNode> after = conversationStateService.mergeAsUser(
                id, entries, AuthenticatedPrincipals.principalId(authentication));
        shapeObservations.observeForConversation(id, entries, StateShapeObservationService.Source.PATCH);
        return new ConversationStateResponse(id, conversationStateService.toJson(after));
    }

    /**
     * Most-recent-first list of an environment's conversations — across every agent in it, not just
     * one — for the "View conversations" list. Filterable by root agent, a directly-called tool
     * name, a delegated subagent slug, and/or a creation-time range; see
     * {@link ConversationService#listByEnvironment} for the exact filter semantics and its
     * documented gaps.
     */
    @GetMapping("/api/v1/environments/{envId}/conversations")
    public List<ConversationSummary> list(
            @PathVariable UUID envId,
            @RequestParam(required = false) UUID agentId,
            @RequestParam(required = false) String toolName,
            @RequestParam(required = false) String subagentSlug,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) Integer limit) {
        int cappedLimit = limit == null || limit <= 0
                ? ConversationService.DEFAULT_LIMIT
                : Math.min(limit, MAX_LIMIT);
        ConversationService.Filter filter =
                new ConversationService.Filter(agentId, toolName, subagentSlug, from, to);
        return conversationService.listByEnvironment(envId, filter, cappedLimit);
    }

    /**
     * One conversation's full chronological debug timeline — messages, tool calls, KB retrievals,
     * and agent/subagent invocation start/end markers, aggregated into one ordered array. See
     * {@link ConversationService#getTimeline} / {@code TimelineEvent}'s javadoc for the exact
     * event shape.
     */
    @GetMapping("/api/v1/conversations/{id}/timeline")
    public ConversationTimeline timeline(@PathVariable UUID id) {
        return conversationService.getTimeline(id);
    }

    /**
     * The conversation's active agent (docs/agent-routing.md): {@code {conversationId, rootAgent,
     * activeAgent, stack: [{agent, reason, from, at}]}}, agents as {@code {id, slug, name}}.
     */
    @GetMapping("/api/v1/conversations/{id}/active-agent")
    public ActiveAgentService.ActiveAgentView activeAgent(@PathVariable UUID id) {
        return activeAgentService.view(id);
    }

    /** Pops the active-agent stack to the root agent (the next turn is answered by the root agent). */
    @PostMapping("/api/v1/conversations/{id}/active-agent/reset")
    public ActiveAgentService.ActiveAgentView resetActiveAgent(
            @PathVariable UUID id, Authentication authentication) {
        return activeAgentService.reset(id, AuthenticatedPrincipals.principalId(authentication));
    }

    /**
     * Generic metadata scaffold write — shallow key-set merge onto {@code conversations.metadata}.
     * The entire scope of this pass; no classifier role/pipeline exists yet. See
     * {@link ConversationService#mergeMetadata} for the exact merge semantics.
     */
    public record UpdateMetadataRequest(Map<String, Object> metadata) {
    }

    @PatchMapping("/api/v1/conversations/{id}/metadata")
    public ConversationSummary updateMetadata(@PathVariable UUID id, @RequestBody UpdateMetadataRequest request) {
        return conversationService.mergeMetadata(id, request.metadata());
    }

    @GetMapping(path = "/api/v1/conversations/{id}/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(@PathVariable UUID id, @RequestParam String message) {
        return chatExecutionService.streamTurn(id, message).map(this::toServerSentEvent);
    }

    private ServerSentEvent<String> toServerSentEvent(ChatEvent event) {
        return switch (event) {
            case ChatEvent.TokenEvent token -> sse("token", token.token());
            case ChatEvent.ToolCallStartEvent start -> sse("tool_call.start",
                    writeJson(Map.of("id", start.id(), "toolName", start.toolName(), "args", nullToEmpty(start.argumentsJson()))));
            case ChatEvent.ToolCallEndEvent end -> sse("tool_call.end",
                    writeJson(Map.of("id", end.id(), "result", nullToEmpty(end.result()), "latencyMs", end.latencyMs())));
            case ChatEvent.DelegationStartEvent delegation -> sse("delegation.start",
                    writeJson(Map.of("childAgentSlug", delegation.childAgentSlug())));
            case ChatEvent.DoneEvent done -> sse("message.done", writeJson(Map.of("fullResponse", done.fullResponse())));
            case ChatEvent.ErrorEvent error -> {
                // The failing hop's agent (docs/agent-routing.md), when the turn got that far.
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("message", nullToEmpty(error.message()));
                if (error.agent() != null) {
                    data.put("agent", error.agent());
                }
                if (error.hop() != null) {
                    data.put("hop", error.hop());
                }
                yield sse("error", writeJson(data));
            }
            // Human handoff: `handoff` {phase: relayed|requested, ...data}. A relayed turn then ends
            // with an empty message.done (the AI did not answer).
            case ChatEvent.HandoffEvent handoff -> {
                Map<String, Object> data = new LinkedHashMap<>(handoff.data());
                data.put("phase", handoff.phase());
                yield sse("handoff", writeJson(data));
            }
            // Agent routing: `agent` (hop start), `agent_transfer`, `agent_return`.
            case ChatEvent.AgentEvent agent -> sse(switch (agent.phase()) {
                case "transfer" -> "agent_transfer";
                case "return" -> "agent_return";
                case "hop_cap_reached" -> "hop_cap_reached";
                default -> "agent";
            }, writeJson(agent.data()));
        };
    }

    private static ServerSentEvent<String> sse(String eventName, String data) {
        return ServerSentEvent.<String>builder().event(eventName).data(sseFieldValue(data)).build();
    }

    /**
     * Spring writes each line of an event's data as {@code data:<line>}, with no space after the
     * colon. An SSE client (the browser's {@code EventSource}, and every spec-compliant parser)
     * drops ONE leading space from each field value, so a streamed token such as {@code " world"}
     * arrived as {@code "world"} and the chat console glued every word together. Prefixing every
     * line with the one space the spec strips makes the client see the exact value; newlines keep
     * working because Spring still splits the value into one {@code data:} line per line.
     */
    static String sseFieldValue(String data) {
        return " " + data.replace("\n", "\n ");
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
