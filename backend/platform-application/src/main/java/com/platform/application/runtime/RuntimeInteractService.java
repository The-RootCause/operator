package com.platform.application.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.chat.ChatEvent;
import com.platform.application.chat.ChatExecutionService;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.chat.TurnExtras;
import com.platform.application.function.FunctionHookService;
import com.platform.application.modelconnection.ModelRoleDefaults;
import com.platform.application.state.StateShapeObservationService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code POST /v4/interact} and {@code /v4/interact/stream}: maps a Voiceflow V4 action onto this
 * platform's chat turn ({@link ChatExecutionService#streamTurn}, so tools, delegation, KB retrieval,
 * secret redaction, webhooks and tracing are exactly the native chat path) and the turn's
 * {@link ChatEvent}s onto V4 traces.
 *
 * <p>Two phases so the HTTP layer can still answer 400/404/409 before an SSE stream starts:
 * {@link #prepare} does validation and every pre-turn side effect (variables merge, launch flag,
 * session end, handoff relay), {@link #run}/{@link #stream} run the turn (if any).
 *
 * <p><b>Action mapping</b> (docs/voiceflow-v4-compat.md): {@code launch} (409 on a second launch;
 * object payload merged into variables; no greeting turn — agents have no greeting field, so no
 * traces), {@code text}, {@code event} ({@code "[event: <name>] <label>"}), {@code intent}
 * ({@code payload.query}, else the intent name; entities merged under the {@code entities}
 * variable), {@code action} ({@code payload.label}), {@code no-reply} ({@code "[user did not
 * reply]"}), {@code dtmf} ({@code "DTMF: <digits>"}), {@code file} (see
 * {@link RuntimeAttachmentService}), {@code end} (session ended, {@code end} trace) and
 * {@code live-agent-handoff} ({@link HandoffPort#handleAction}, 400 {@code handoff_not_configured}
 * without an integration). The non-text actions record their V4 action on the user message's
 * {@code metadata.v4Action}. While {@link HandoffPort#isHandedOver} is true, user-input actions are
 * relayed via {@link HandoffPort#relayUserInput} instead of running the AI.
 *
 * <p><b>Traces</b>: {@code text} ({@code {message}}), {@code visual} (markdown images in the reply,
 * or tool results shaped {@code {"type":"image","url":...}}), {@code end} (only when the session
 * ends), {@code completion} (stream only: {@code start}, {@code content}..., {@code end}) and
 * {@code debug} (tool calls, delegations, attachment notes — only with {@code debug=true}; a failed
 * turn always yields a {@code debug} trace with {@code level: "error"}).
 */
@Service
public class RuntimeInteractService {

    static final Set<String> USER_INPUT_ACTIONS = Set.of("text", "event", "intent", "action", "no-reply", "dtmf", "file");
    private static final Pattern MARKDOWN_IMAGE = Pattern.compile("!\\[([^\\]]*)\\]\\((https?://[^\\s)]+)(?:\\s+\"[^\"]*\")?\\)");

    /** One action request. */
    public record InteractRequest(String type, JsonNode payload, JsonNode variables, boolean debug) {
    }

    /** The turn to run after {@link #prepare}, if any. */
    record Turn(UUID conversationId, String userText, TurnExtras extras) {
    }

    /** Output of {@link #prepare}: traces before the turn, the turn (nullable), traces after it. */
    public record Prepared(List<Map<String, Object>> before, Turn turn, List<Map<String, Object>> after, boolean debug) {
        public boolean hasTurn() {
            return turn != null;
        }
    }

    private final RuntimeSessionService sessions;
    private final ChatExecutionService chat;
    private final ConversationStateService state;
    private final StateShapeObservationService shapes;
    private final RuntimeAttachmentService attachments;
    private final HandoffPort handoff;
    private final ConversationRepository conversations;
    private final AgentRepository agents;
    private final ModelConfigRepository modelConfigs;
    private final EnvironmentRepository environments;
    private final ObjectMapper objectMapper;
    /** Optional: the launch greeting (conversation.started function messages). */
    private final ObjectProvider<FunctionHookService> functionHookService;

    public RuntimeInteractService(RuntimeSessionService sessions, ChatExecutionService chat, ConversationStateService state,
                                  StateShapeObservationService shapes, RuntimeAttachmentService attachments,
                                  HandoffPort handoff, ConversationRepository conversations, AgentRepository agents,
                                  ModelConfigRepository modelConfigs, EnvironmentRepository environments,
                                  ObjectMapper objectMapper,
                                  ObjectProvider<FunctionHookService> functionHookService) {
        this.functionHookService = functionHookService;
        this.sessions = sessions;
        this.chat = chat;
        this.state = state;
        this.shapes = shapes;
        this.attachments = attachments;
        this.handoff = handoff;
        this.conversations = conversations;
        this.agents = agents;
        this.modelConfigs = modelConfigs;
        this.environments = environments;
        this.objectMapper = objectMapper;
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 1: validate + pre-turn side effects

    public Prepared prepare(RuntimeSessionPrincipal session, InteractRequest request) {
        String type = request.type() == null ? null : request.type().trim();
        if (type == null || type.isEmpty()) {
            throw RuntimeApiException.badRequest("action.type", "action.type is required.");
        }
        JsonNode payload = request.payload() == null ? JsonNodeFactory.instance.nullNode() : request.payload();
        sessions.touch(session.sessionId());
        UUID conversationId = session.conversationId();

        Map<String, JsonNode> variables = state.validateForConversation(conversationId, request.variables(), "variables");
        if (!variables.isEmpty()) {
            state.merge(conversationId, variables, ActorType.SYSTEM, session.actor());
            shapes.observe(session.environmentId(), variables, StateShapeObservationService.Source.V4);
        }

        List<Map<String, Object>> before = new ArrayList<>();
        if (USER_INPUT_ACTIONS.contains(type) && handoff.isHandedOver(conversationId)) {
            String text = relayText(type, payload);
            List<RuntimeFileRef> files = "file".equals(type)
                    ? attachments.parseFiles(payload.path("files"), "action.payload.files") : List.of();
            before.addAll(nullSafe(handoff.relayUserInput(conversationId, UUID.randomUUID().toString(), text, files,
                    context(session))));
            return new Prepared(before, null, List.of(), request.debug());
        }

        return switch (type) {
            case "launch" -> launch(session, payload, request.debug());
            case "end" -> end(session, payload, request.debug());
            case "live-agent-handoff" -> liveAgentHandoff(session, payload, request.debug());
            case "text" -> turn(session, requireText(payload), null, null, request.debug());
            case "event" -> event(session, payload, request.debug());
            case "intent" -> intent(session, payload, request.debug());
            case "action" -> buttonAction(session, payload, request.debug());
            case "no-reply" -> turn(session, "[user did not reply]", actionMeta("no-reply", payload), null, request.debug());
            case "dtmf" -> turn(session, "DTMF: " + dtmfDigits(payload), actionMeta("dtmf", payload), null, request.debug());
            case "file" -> file(session, payload, request.debug());
            default -> throw new RuntimeApiException(400, "unsupported_action",
                    "Unsupported action.type '" + type + "'. Supported: launch, text, event, intent, action, "
                            + "no-reply, dtmf, file, end, live-agent-handoff.", "action.type");
        };
    }

    private Prepared launch(RuntimeSessionPrincipal session, JsonNode payload, boolean debug) {
        Map<String, JsonNode> launchVariables = payload.isObject()
                ? state.validateForConversation(session.conversationId(), payload, "action.payload") : Map.of();
        if (!sessions.markLaunched(session.sessionId())) {
            throw new RuntimeApiException(409, "session_already_launched",
                    "This session was already launched; send text or other actions, or create a new session.");
        }
        if (!launchVariables.isEmpty()) {
            state.merge(session.conversationId(), launchVariables, ActorType.SYSTEM, session.actor());
            shapes.observe(session.environmentId(), launchVariables, StateShapeObservationService.Source.V4);
        }
        // The greeting comes from conversation.started functions (docs/functions.md "Conversation
        // hooks"): they ran when the session's conversation was created; launch (once per session)
        // returns their messages as text traces. No LLM turn.
        List<Map<String, Object>> opening = new ArrayList<>();
        FunctionHookService hooks = functionHookService.getIfAvailable();
        if (hooks != null) {
            hooks.openingMessages(session.conversationId())
                    .forEach(m -> opening.add(trace("text", Map.of("message", m.content()))));
        }
        return new Prepared(opening, null, List.of(), debug);
    }

    private Prepared end(RuntimeSessionPrincipal session, JsonNode payload, boolean debug) {
        String reason = payload.isObject()
                ? firstText(payload, "reason", "endReason")
                : payload.isTextual() ? payload.asText() : null;
        sessions.end(session.sessionId(), reason);
        return new Prepared(List.of(), null, List.of(trace("end", Map.of())), debug);
    }

    private Prepared liveAgentHandoff(RuntimeSessionPrincipal session, JsonNode payload, boolean debug) {
        if (!handoff.isConfigured(session.projectId())) {
            throw new HandoffPort.HandoffNotConfiguredException(
                    "This project has no human handoff integration configured.");
        }
        List<Map<String, Object>> traces = nullSafe(handoff.handleAction(
                session.conversationId(), UUID.randomUUID().toString(), payload, context(session)));
        return new Prepared(traces, null, List.of(), debug);
    }

    private Prepared event(RuntimeSessionPrincipal session, JsonNode payload, boolean debug) {
        String name = payload.path("event").isObject() ? text(payload.path("event"), "name") : text(payload, "name");
        if (name == null && payload.path("event").isTextual()) {
            name = payload.path("event").asText();
        }
        if (name == null || name.isBlank()) {
            throw RuntimeApiException.badRequest("action.payload.event.name", "An event action needs payload.event.name.");
        }
        String label = firstText(payload, "label");
        String input = "[event: " + name + "]" + (label == null || label.isBlank() ? "" : " " + label);
        ObjectNode meta = actionMeta("event", payload);
        ((ObjectNode) meta.get("v4Action")).put("name", name);
        return turn(session, input, meta, null, debug);
    }

    private Prepared intent(RuntimeSessionPrincipal session, JsonNode payload, boolean debug) {
        String query = text(payload, "query");
        String intentName = text(payload.path("intent"), "name");
        String input = query != null && !query.isBlank() ? query : intentName;
        if (input == null || input.isBlank()) {
            throw RuntimeApiException.badRequest("action.payload.query", "An intent action needs payload.query or payload.intent.name.");
        }
        JsonNode entities = payload.path("entities");
        if (entities.isArray() && !entities.isEmpty()) {
            ObjectNode merged = existingEntities(session.conversationId());
            for (JsonNode entity : entities) {
                String entityName = text(entity, "name");
                if (entityName != null && !entityName.isBlank()) {
                    merged.set(entityName, entity.has("value") ? entity.get("value") : JsonNodeFactory.instance.nullNode());
                }
            }
            ObjectNode wrapper = objectMapper.createObjectNode();
            wrapper.set("entities", merged);
            Map<String, JsonNode> validated = state.validateForConversation(session.conversationId(), wrapper, "action.payload");
            state.merge(session.conversationId(), validated, ActorType.SYSTEM, session.actor());
            shapes.observe(session.environmentId(), validated, StateShapeObservationService.Source.V4);
        }
        return turn(session, input, actionMeta("intent", payload), null, debug);
    }

    private ObjectNode existingEntities(UUID conversationId) {
        JsonNode existing = state.getState(conversationId).get("entities");
        return existing instanceof ObjectNode object ? object.deepCopy() : objectMapper.createObjectNode();
    }

    private Prepared buttonAction(RuntimeSessionPrincipal session, JsonNode payload, boolean debug) {
        String label = payload.isTextual() ? payload.asText() : text(payload, "label");
        if (label == null || label.isBlank()) {
            throw RuntimeApiException.badRequest("action.payload.label", "An action (button) needs payload.label.");
        }
        return turn(session, label, actionMeta("action", payload), null, debug);
    }

    private Prepared file(RuntimeSessionPrincipal session, JsonNode payload, boolean debug) {
        if (!payload.isObject()) {
            throw RuntimeApiException.badRequest("action.payload", "A file action needs payload {text?, files: [...]}.");
        }
        List<RuntimeFileRef> refs = attachments.parseFiles(payload.path("files"), "action.payload.files");
        if (refs.isEmpty()) {
            throw RuntimeApiException.badRequest("action.payload.files", "A file action needs at least one file.");
        }
        String text = text(payload, "text");
        RuntimeAttachmentService.PreparedFiles prepared = attachments.prepare(
                refs, text, visionCapable(session.conversationId()), "action.payload.files");
        String persisted = text != null && !text.isBlank() ? text
                : "[attachments: " + String.join(", ", refs.stream().map(RuntimeFileRef::filename).toList()) + "]";
        ObjectNode metadata = prepared.metadata();
        metadata.set("v4Action", objectMapper.createObjectNode().put("type", "file"));
        Prepared base = turn(session, persisted, metadata,
                new TurnExtras(prepared.modelText(), prepared.contents(), metadata), debug);
        List<Map<String, Object>> before = debug ? new ArrayList<>(prepared.debugTraces()) : List.of();
        return new Prepared(before, base.turn(), base.after(), debug);
    }

    private Prepared turn(RuntimeSessionPrincipal session, String userText, ObjectNode metadata, TurnExtras extras,
                          boolean debug) {
        TurnExtras effective = extras != null ? extras
                : metadata == null ? TurnExtras.NONE : new TurnExtras(null, List.of(), metadata);
        return new Prepared(List.of(), new Turn(session.conversationId(), userText, effective), List.of(), debug);
    }

    private HandoffPort.SessionContext context(RuntimeSessionPrincipal session) {
        return new HandoffPort.SessionContext(session.projectId(), session.environmentId(), session.sessionId(),
                session.userId(), "api", sessions.versionIdOf(session.sessionId()));
    }

    private String relayText(String type, JsonNode payload) {
        return switch (type) {
            case "text" -> payload.isTextual() ? payload.asText() : text(payload, "message");
            case "file" -> text(payload, "text");
            case "action" -> payload.isTextual() ? payload.asText() : text(payload, "label");
            case "intent" -> firstText(payload, "query");
            case "dtmf" -> "DTMF: " + dtmfDigits(payload);
            case "no-reply" -> "[user did not reply]";
            default -> payload.isTextual() ? payload.asText() : payload.toString();
        };
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 2: run the turn

    /** Non-streaming: every trace of the turn, collected. */
    public List<Map<String, Object>> run(Prepared prepared) {
        List<Map<String, Object>> traces = new ArrayList<>(prepared.before());
        if (prepared.hasTurn()) {
            List<Map<String, Object>> turnTraces = turnTraces(prepared, false).collectList().block();
            if (turnTraces != null) {
                traces.addAll(turnTraces);
            }
        }
        traces.addAll(prepared.after());
        return traces;
    }

    /** Streaming: the same traces plus {@code completion} start/content/end while tokens arrive. */
    public Flux<Map<String, Object>> stream(Prepared prepared) {
        Flux<Map<String, Object>> turn = prepared.hasTurn() ? turnTraces(prepared, true) : Flux.empty();
        return Flux.fromIterable(prepared.before()).concatWith(turn).concatWith(Flux.fromIterable(prepared.after()));
    }

    private Flux<Map<String, Object>> turnTraces(Prepared prepared, boolean streaming) {
        Turn turn = prepared.turn();
        boolean debug = prepared.debug();
        AtomicBoolean completionStarted = new AtomicBoolean(false);
        Set<String> toolImages = new LinkedHashSet<>();
        return chat.streamTurn(turn.conversationId(), turn.userText(), turn.extras())
                .concatMapIterable(event -> {
                    List<Map<String, Object>> out = new ArrayList<>();
                    if (event instanceof ChatEvent.TokenEvent token) {
                        if (streaming && token.token() != null && !token.token().isEmpty()) {
                            if (completionStarted.compareAndSet(false, true)) {
                                out.add(trace("completion", Map.of("state", "start")));
                            }
                            Map<String, Object> content = new LinkedHashMap<>();
                            content.put("state", "content");
                            content.put("content", token.token());
                            out.add(trace("completion", content));
                        }
                    } else if (event instanceof ChatEvent.ToolCallStartEvent start) {
                        if (debug) {
                            out.add(debugTrace("tool", "Called tool: " + start.toolName(), "info"));
                        }
                    } else if (event instanceof ChatEvent.ToolCallEndEvent end) {
                        toolImages.addAll(imageUrlsFromToolResult(end.result()));
                    } else if (event instanceof ChatEvent.DelegationStartEvent delegation) {
                        if (debug) {
                            out.add(debugTrace("delegation", "Delegated to subagent: " + delegation.childAgentSlug(), "info"));
                        }
                    } else if (event instanceof ChatEvent.DoneEvent done) {
                        if (completionStarted.get()) {
                            out.add(trace("completion", Map.of("state", "end")));
                        }
                        String text = done.fullResponse() == null ? "" : done.fullResponse();
                        if (!text.isEmpty()) {
                            out.add(trace("text", Map.of("message", text)));
                        }
                        Set<String> images = new LinkedHashSet<>(markdownImageUrls(text));
                        images.addAll(toolImages);
                        for (String url : images) {
                            out.add(visualTrace(url));
                        }
                    } else if (event instanceof ChatEvent.ErrorEvent) {
                        if (completionStarted.get()) {
                            out.add(trace("completion", Map.of("state", "end")));
                        }
                        out.add(debugTrace("error", "The agent turn failed.", "error"));
                    } else {
                        out.addAll(extraTraces(event));
                    }
                    return out;
                });
    }

    /** {@code HandoffEvent} (human handoff feature) contributes its {@code data.traces}, if any. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> extraTraces(ChatEvent event) {
        if (event instanceof ChatEvent.HandoffEvent handoffEvent && handoffEvent.data() != null
                && handoffEvent.data().get("traces") instanceof List<?> list) {
            List<Map<String, Object>> traces = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> trace) {
                    traces.add((Map<String, Object>) trace);
                }
            }
            return traces;
        }
        return List.of();
    }

    // ---------------------------------------------------------------------------------------------
    // helpers

    static Map<String, Object> trace(String type, Map<String, Object> payload) {
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("type", type);
        trace.put("payload", payload);
        return trace;
    }

    static Map<String, Object> debugTrace(String kind, String message, String level) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", kind);
        payload.put("message", message);
        payload.put("level", level);
        return trace("debug", payload);
    }

    static Map<String, Object> visualTrace(String url) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("visualType", "image");
        payload.put("image", url);
        payload.put("canvasVisibility", "full");
        return trace("visual", payload);
    }

    static List<String> markdownImageUrls(String text) {
        List<String> urls = new ArrayList<>();
        if (text == null) {
            return urls;
        }
        Matcher matcher = MARKDOWN_IMAGE.matcher(text);
        while (matcher.find()) {
            urls.add(matcher.group(2));
        }
        return urls;
    }

    /** Tool results shaped {@code {"type":"image","url":"https://..."}} (or an array of them). */
    List<String> imageUrlsFromToolResult(String result) {
        List<String> urls = new ArrayList<>();
        if (result == null || result.isBlank() || !(result.trim().startsWith("{") || result.trim().startsWith("["))) {
            return urls;
        }
        try {
            JsonNode node = objectMapper.readTree(result);
            List<JsonNode> candidates = new ArrayList<>();
            if (node.isArray()) {
                node.forEach(candidates::add);
            } else {
                candidates.add(node);
            }
            for (JsonNode candidate : candidates) {
                if ("image".equals(candidate.path("type").asText(null))) {
                    String url = candidate.path("url").asText(candidate.path("image").asText(null));
                    if (url != null && (url.startsWith("https://") || url.startsWith("http://"))) {
                        urls.add(url);
                    }
                }
            }
        } catch (Exception ignored) {
            // not JSON
        }
        return urls;
    }

    private ObjectNode actionMeta(String type, JsonNode payload) {
        ObjectNode action = objectMapper.createObjectNode();
        action.put("type", type);
        if (payload != null && !payload.isNull() && !payload.isMissingNode()) {
            action.set("payload", payload);
        }
        ObjectNode meta = objectMapper.createObjectNode();
        meta.set("v4Action", action);
        return meta;
    }

    private static String requireText(JsonNode payload) {
        if (payload.isTextual()) {
            return payload.asText();
        }
        String message = payload.isObject() ? firstText(payload, "message", "text") : null;
        if (message == null) {
            throw RuntimeApiException.badRequest("action.payload", "A text action needs a string payload.");
        }
        return message;
    }

    private static String dtmfDigits(JsonNode payload) {
        String digits = payload.isTextual() || payload.isNumber() ? payload.asText() : firstText(payload, "digits", "value");
        if (digits == null || digits.isBlank()) {
            throw RuntimeApiException.badRequest("action.payload", "A dtmf action needs the digits as payload.");
        }
        return digits;
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value != null && value.isValueNode() && !value.isNull() ? value.asText() : null;
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = text(node, field);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static List<Map<String, Object>> nullSafe(List<Map<String, Object>> traces) {
        return traces == null ? List.of() : traces;
    }

    /** Whether the conversation's agent model takes image input (see {@link VisionSupport}). */
    boolean visionCapable(UUID conversationId) {
        ConversationEntity conversation = conversations.findById(conversationId).orElse(null);
        if (conversation == null) {
            return false;
        }
        AgentEntity agent = agents.findById(conversation.getAgentId()).orElse(null);
        UUID modelConfigId = agent == null ? null : agent.getModelConfigId();
        if (modelConfigId == null) {
            modelConfigId = environments.findById(conversation.getEnvironmentId())
                    .flatMap(env -> new ModelRoleDefaults(modelConfigs).defaultChatModelConfigId(env.getProjectId()))
                    .orElse(null);
        }
        if (modelConfigId == null) {
            return false;
        }
        ModelConfigEntity model = modelConfigs.findById(modelConfigId).orElse(null);
        return model != null && VisionSupport.supportsImages(model.getModelName(), model.getParams());
    }
}
