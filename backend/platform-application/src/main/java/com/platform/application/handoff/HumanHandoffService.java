package com.platform.application.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.handoff.CustomHandoffClient.CallResult;
import com.platform.application.handoff.CustomHandoffClient.HandoffCallException;
import com.platform.application.runtime.HandoffPort;
import com.platform.application.runtime.RuntimeFileRef;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.langchain4j.observability.OpenInferenceSpans;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationHandoffEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.HandoffIntegrationEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ConversationHandoffRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.platform.application.handoff.HandoffSupport.agentMap;
import static com.platform.application.handoff.HandoffSupport.debugTrace;
import static com.platform.application.handoff.HandoffSupport.fileRef;
import static com.platform.application.handoff.HandoffSupport.firstText;
import static com.platform.application.handoff.HandoffSupport.textOrNull;
import static com.platform.application.handoff.HandoffSupport.textTrace;
import static com.platform.application.handoff.HandoffSupport.truncate;

/**
 * The real {@link HandoffPort}: Voiceflow-compatible custom human handoff. See
 * {@code docs/voiceflow-v4-compat.md} and {@code backend/CLAUDE.md} "Human handoff".
 *
 * <p><b>Lifecycle</b> ({@code conversation_handoffs.status}): {@code REQUESTED} (we called
 * {@code POST /conversations} and the service accepted) → {@code ACTIVE} (inbound {@code agent.joined}
 * or a first agent message) → {@code ENDED} (inbound {@code conversation.ended}, or the user sent
 * {@code return_to_voiceflow}/{@code continue_conversation}, which calls
 * {@code POST /conversations/{id}/end}). A create call that fails after retries is {@code FAILED}.
 * While REQUESTED/ACTIVE, {@code conversations.status = HANDED_OVER} and the AI does not answer: the
 * V4 runtime and native chat ({@code ChatExecutionService.streamTurn}) both relay user input here.
 *
 * <p><b>Structure.</b> This class owns the entry points (start, relay, actions, return to the AI,
 * read views). Collaborators: {@link HandoffOutboundDispatcher} (the HTTP calls and their
 * idempotency keys), {@link HandoffRequestBuilder} (the create body: end user, summary,
 * transcript), {@link HandoffTransitions} (joined / agent messages / ended, also applied by
 * {@link HandoffInboundWebhookService}) and {@link HandoffRecorder} (status flip, notices, timeline
 * events, live bus, spans).
 *
 * <p>The HTTP calls run outside any DB transaction; each repository write is its own. Nothing in
 * this package's handoff flow is {@code @Transactional}.
 */
@Service
@Primary
public class HumanHandoffService implements HandoffPort {

    private static final Logger log = LoggerFactory.getLogger(HumanHandoffService.class);

    public static final String HANDED_OVER = "HANDED_OVER";
    static final Set<String> LIVE = Set.of("REQUESTED", "ACTIVE");
    static final String DEFAULT_CONNECT_MESSAGE = "Connecting you to a human agent…";
    /** Transcript role of a service notice (the connect message, joined/ended messages). */
    public static final String ROLE_NOTICE = "handoff";
    public static final String ROLE_HUMAN_AGENT = "human_agent";

    private final HandoffIntegrationService integrations;
    private final ConversationHandoffRepository handoffRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final HandoffOutboundDispatcher dispatcher;
    private final HandoffRequestBuilder requestBuilder;
    private final HandoffRecorder recorder;
    private final HandoffTransitions transitions;
    private final WebhookDeliveryService webhookDeliveryService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public HumanHandoffService(HandoffIntegrationService integrations, ConversationHandoffRepository handoffRepository,
                               EnvironmentRepository environmentRepository, ProjectRepository projectRepository,
                               HandoffOutboundDispatcher dispatcher, HandoffRequestBuilder requestBuilder,
                               HandoffRecorder recorder, HandoffTransitions transitions,
                               WebhookDeliveryService webhookDeliveryService, AuditService auditService,
                               ObjectMapper objectMapper) {
        this.integrations = integrations;
        this.handoffRepository = handoffRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.dispatcher = dispatcher;
        this.requestBuilder = requestBuilder;
        this.recorder = recorder;
        this.transitions = transitions;
        this.webhookDeliveryService = webhookDeliveryService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** API view of one handoff. */
    public record HandoffView(UUID id, UUID conversationId, UUID integrationId, String externalConversationId,
                              String status, String triggerSource, String queueId, String reason, String summary,
                              Map<String, Object> agent, String endReason, String lastError,
                              Instant requestedAt, Instant startedAt, Instant endedAt) {
    }

    // ---------------------------------------------------------------------------------------------
    // HandoffPort
    // ---------------------------------------------------------------------------------------------

    @Override
    public boolean isConfigured(UUID projectId) {
        return integrations.enabledFor(projectId).isPresent();
    }

    @Override
    public boolean isHandedOver(UUID conversationId) {
        return conversationId != null && handoffRepository.existsByConversationIdAndStatusIn(conversationId, LIVE);
    }

    @Override
    public List<Map<String, Object>> startHandoff(UUID conversationId, String reason, String summary, SessionContext ctx) {
        return start(conversationId, reason, summary, null, ctx, "ACTION");
    }

    @Override
    public List<Map<String, Object>> relayUserInput(UUID conversationId, String turnId, String text,
                                                    List<RuntimeFileRef> files, SessionContext ctx) {
        ConversationHandoffEntity handoff = liveHandoff(conversationId)
                .orElseThrow(() -> new IllegalArgumentException("This conversation is not handed over to a human agent."));
        String turn = turnId == null || turnId.isBlank() ? UUID.randomUUID().toString() : turnId;
        List<RuntimeFileRef> attachments = files == null ? List.of() : files.stream()
                .filter(f -> f != null && f.url() != null && !f.url().isBlank()).toList();
        return recorder.traceHandoff(HandoffTracing.RELAY, handoff, op -> {
            op.input(text);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("turn_id", turn);
            metadata.put("files", attachments.size());
            metadata.put("channel", ctx != null && ctx.channel() != null ? ctx.channel() : "chat");
            op.metadata(metadata);
            return relay(handoff, conversationId, turn, text, attachments, op);
        });
    }

    private List<Map<String, Object>> relay(ConversationHandoffEntity handoff, UUID conversationId, String turn, String text,
                                            List<RuntimeFileRef> attachments, HandoffTracing.Op op) {

        // The relayed user turn is part of the transcript (the AI sees it after the handoff ends).
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.putObject("handoff").put("id", handoff.getId().toString()).put("relayed", true);
        if (!attachments.isEmpty()) {
            metadata.set("attachments", recorder.attachmentsJson(attachments));
        }
        recorder.saveMessage(conversationId, "user", text == null ? "" : text, metadata);

        if (handoff.getExternalConversationId() == null) {
            op.attr("handoff.relay.delivered", "false").attr("handoff.relay.skipped", "still_connecting");
            return List.of(debugTrace("Human handoff is still connecting; your message was saved but not delivered."));
        }
        HandoffIntegrationEntity integration = integrationOf(handoff);
        if (integration == null) {
            op.attr("handoff.relay.delivered", "false").fail("The handoff integration was removed.");
            return List.of(debugTrace("The handoff integration was removed; the message could not be delivered."));
        }
        List<Map<String, Object>> traces = new ArrayList<>();
        int sent = 0;
        try {
            if (text != null && !text.isBlank()) {
                dispatcher.sendText(integration, handoff.getExternalConversationId(), conversationId, turn, text);
                sent++;
            }
            for (int i = 0; i < attachments.size(); i++) {
                dispatcher.sendFile(integration, handoff.getExternalConversationId(), conversationId, turn, i,
                        attachments.get(i));
                sent++;
            }
            recorder.recordEvent(handoff, "relayed", Map.of("messages", sent, "turnId", turn));
            op.attr("handoff.relay.messages", sent).attr("handoff.relay.delivered", "true");
        } catch (HandoffCallException e) {
            op.attr("handoff.relay.messages", sent).attr("handoff.relay.delivered", "false")
                    .attr("http.response.status_code", e.status() == null ? null : String.valueOf(e.status()))
                    .fail("Relay to the handoff service failed: " + e.getMessage());
            handoff.setLastError(truncate(e.getMessage(), 2000));
            handoffRepository.save(handoff);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("error", e.getMessage());
            detail.put("status", e.status());
            detail.put("attempts", e.attempts());
            detail.put("turnId", turn);
            recorder.recordEvent(handoff, "relay_failed", detail);
            Map<String, Object> trace = debugTrace("Could not deliver your message to the human agent: " + e.getMessage());
            traces.add(trace);
            recorder.publish(conversationId, "relay_failed", List.of(trace), Map.of("handoffId", handoff.getId().toString()));
        }
        return traces;
    }

    @Override
    public List<Map<String, Object>> handleAction(UUID conversationId, String turnId, JsonNode payload, SessionContext ctx) {
        String type = payload == null ? "" : payload.path("type").asText("");
        ConversationEntity conversation = recorder.conversation(conversationId);
        UUID projectId = projectIdOf(conversation);
        switch (type) {
            case "message" -> {
                requireConfiguredOrLive(projectId, conversationId);
                String text = firstText(payload, "message", "text");
                if (!isHandedOver(conversationId)) {
                    throw new IllegalArgumentException("live-agent-handoff message: this conversation has no active handoff.");
                }
                return relayUserInput(conversationId, turnId, text, List.of(), ctx);
            }
            case "file_upload" -> {
                requireConfiguredOrLive(projectId, conversationId);
                if (!isHandedOver(conversationId)) {
                    throw new IllegalArgumentException("live-agent-handoff file_upload: this conversation has no active handoff.");
                }
                return relayUserInput(conversationId, turnId, firstText(payload, "message", "text"), files(payload), ctx);
            }
            case "continue_conversation", "return_to_voiceflow" -> {
                Optional<ConversationHandoffEntity> live = liveHandoff(conversationId);
                if (live.isEmpty()) {
                    requireConfiguredOrLive(projectId, conversationId);
                    return List.of(debugTrace("No active human handoff; the AI is already answering."));
                }
                return endFromUser(live.get(), type);
            }
            case "", "start", "request" -> {
                return start(conversationId, firstText(payload, "reason"), firstText(payload, "summary"),
                        firstText(payload, "queueId"), ctx, "ACTION");
            }
            default -> throw new IllegalArgumentException("Unsupported live-agent-handoff payload type: " + type
                    + " (expected message, file_upload, continue_conversation or return_to_voiceflow).");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Native chat / tool entry points
    // ---------------------------------------------------------------------------------------------

    /** The {@code request_human_handoff} tool: same as an action, recorded with trigger TOOL. */
    public List<Map<String, Object>> startFromTool(UUID conversationId, String reason, String summary) {
        return start(conversationId, reason, summary, null, null, "TOOL");
    }

    /** Native chat ({@code /api/v1}) user message while handed over. */
    public List<Map<String, Object>> relayFromNativeChat(UUID conversationId, String text) {
        return relayUserInput(conversationId, UUID.randomUUID().toString(), text, List.of(), null);
    }

    /** The user (or an operator in the platform UI) hands the conversation back to the AI. */
    public List<Map<String, Object>> returnToAi(UUID conversationId) {
        return liveHandoff(conversationId)
                .map(h -> endFromUser(h, "return_to_voiceflow"))
                .orElseGet(() -> List.of(debugTrace("No active human handoff; the AI is already answering.")));
    }

    public Optional<HandoffView> current(UUID conversationId) {
        List<ConversationHandoffEntity> all = handoffRepository.findByConversationIdOrderByRequestedAtAsc(conversationId);
        return all.isEmpty() ? Optional.empty() : Optional.of(view(all.get(all.size() - 1)));
    }

    public List<HandoffView> history(UUID conversationId) {
        return handoffRepository.findByConversationIdOrderByRequestedAtAsc(conversationId).stream().map(this::view).toList();
    }

    // ---------------------------------------------------------------------------------------------
    // Start
    // ---------------------------------------------------------------------------------------------

    List<Map<String, Object>> start(UUID conversationId, String reason, String summary, String queueIdOverride,
                                    SessionContext ctx, String trigger) {
        ConversationEntity conversation = recorder.conversation(conversationId);
        EnvironmentEntity environment = environmentRepository.findById(conversation.getEnvironmentId())
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + conversation.getEnvironmentId()));
        ProjectEntity project = projectRepository.findById(environment.getProjectId())
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + environment.getProjectId()));
        HandoffIntegrationEntity integration = integrations.enabledFor(project.getId())
                .orElseThrow(() -> new HandoffNotConfiguredException(
                        "This project has no enabled human handoff integration."));

        if (isHandedOver(conversationId)) {
            return List.of(debugTrace("This conversation is already handed over to a human agent."));
        }
        HandoffTracing.Target target = new HandoffTracing.Target(conversationId, environment.getId(), project.getId(),
                conversation.getPrincipalId());
        return recorder.tracing().trace(HandoffTracing.START, target, op -> startTraced(conversation, environment, project,
                integration, reason, summary, queueIdOverride, ctx, trigger, op));
    }

    private List<Map<String, Object>> startTraced(ConversationEntity conversation, EnvironmentEntity environment,
                                                  ProjectEntity project, HandoffIntegrationEntity integration,
                                                  String reason, String summary, String queueIdOverride,
                                                  SessionContext ctx, String trigger, HandoffTracing.Op op) {
        UUID conversationId = conversation.getId();
        op.attr(HandoffTracing.TRIGGER, trigger).attr(HandoffTracing.INTEGRATION_ID, integration.getId().toString());
        String effectiveSummary = summary == null || summary.isBlank()
                ? requestBuilder.generatedSummary(conversationId, reason) : summary.trim();
        String queueId = queueIdOverride != null && !queueIdOverride.isBlank() ? queueIdOverride : integration.getDefaultQueueId();

        ConversationHandoffEntity handoff;
        try {
            handoff = handoffRepository.saveAndFlush(ConversationHandoffEntity.builder()
                    .conversationId(conversationId)
                    .integrationId(integration.getId())
                    .projectId(project.getId())
                    .status("REQUESTED")
                    .triggerSource(trigger)
                    .queueId(queueId)
                    .reason(truncate(reason, 2000))
                    .summary(truncate(effectiveSummary, 4000))
                    .requestedAt(Instant.now())
                    .build());
        } catch (DataIntegrityViolationException raced) {
            op.attr("handoff.outcome", "already_handed_over");
            return List.of(debugTrace("This conversation is already handed over to a human agent."));
        }
        recorder.setConversationStatus(conversationId, HANDED_OVER);
        op.handoff(handoff);
        Map<String, Object> input = new LinkedHashMap<>();
        if (reason != null && !reason.isBlank()) {
            input.put("reason", reason);
        }
        input.put("summary", effectiveSummary);
        op.input(OpenInferenceSpans.json(input));
        Map<String, Object> spanMetadata = new LinkedHashMap<>();
        spanMetadata.put("trigger", trigger.toLowerCase());
        spanMetadata.put("channel", ctx != null && ctx.channel() != null ? ctx.channel() : "chat");
        if (ctx != null && ctx.sessionId() != null) {
            spanMetadata.put("runtime_session_id", ctx.sessionId().toString());
        }
        op.metadata(spanMetadata);

        Map<String, Object> body = requestBuilder.createBody(conversation, environment, project, ctx, queueId,
                effectiveSummary, reason, trigger, handoff.getId());
        CallResult result;
        String externalId;
        try {
            result = dispatcher.createConversation(integration, conversationId, handoff.getId(), body);
            externalId = result.body() == null ? null : textOrNull(result.body().get("conversationId"));
            if (externalId == null) {
                throw new HandoffCallException("The handoff service response had no conversationId", result.status(),
                        result.attempts(), null);
            }
        } catch (HandoffCallException e) {
            List<Map<String, Object>> failed = failStart(handoff, conversation, environment, project, e);
            op.handoff(handoff).attr("http.response.status_code", e.status() == null ? null : String.valueOf(e.status()))
                    .fail("Handoff service create failed: " + e.getMessage());
            return failed;
        }

        String message = result.body() == null ? null : textOrNull(result.body().get("message"));
        if (message == null) {
            message = DEFAULT_CONNECT_MESSAGE;
        }
        handoff.setExternalConversationId(truncate(externalId, 255));
        handoff = handoffRepository.save(handoff);
        recorder.saveNotice(conversationId, message, handoff, null);
        recorder.recordEvent(handoff, "requested", Map.of("externalConversationId", externalId, "trigger", trigger,
                "message", message));

        auditService.record(ActorType.SYSTEM, "handoff", "conversation.handoff.request", "conversation", conversationId,
                null, objectMapper.valueToTree(Map.of("handoffId", handoff.getId().toString(), "trigger", trigger,
                        "integrationId", integration.getId().toString())),
                null, null, project.getOrganizationId(), project.getId(), environment.getId());
        Map<String, Object> hookData = new LinkedHashMap<>();
        hookData.put("handoffId", handoff.getId().toString());
        hookData.put("externalConversationId", externalId);
        hookData.put("trigger", trigger);
        hookData.put("reason", reason);
        hookData.put("queueId", queueId);
        webhookDeliveryService.deliver(environment.getId(), environment.getBranchName(),
                WebhookEventType.CONVERSATION_HANDOFF_REQUESTED, hookData, conversationId, conversation.getAgentId());

        List<Map<String, Object>> traces = List.of(textTrace(message, Map.of(
                "handoff", Map.of("event", "chat_started", "conversationID", externalId))));
        recorder.publish(conversationId, "requested", traces, Map.of("handoffId", handoff.getId().toString(), "status", "REQUESTED"));
        op.handoff(handoff).output(message);
        return traces;
    }

    private List<Map<String, Object>> failStart(ConversationHandoffEntity handoff, ConversationEntity conversation,
                                                EnvironmentEntity environment, ProjectEntity project, HandoffCallException e) {
        log.warn("Human handoff create failed for conversation {}: {}", conversation.getId(), e.getMessage());
        handoff.setStatus("FAILED");
        handoff.setLastError(truncate(e.getMessage(), 2000));
        handoff.setEndedAt(Instant.now());
        handoffRepository.save(handoff);
        recorder.setConversationStatus(conversation.getId(), "ACTIVE");
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("error", e.getMessage());
        detail.put("status", e.status());
        detail.put("attempts", e.attempts());
        recorder.recordEvent(handoff, "failed", detail);
        auditService.record(ActorType.SYSTEM, "handoff", "conversation.handoff.failed", "conversation", conversation.getId(),
                null, objectMapper.valueToTree(detail), null, null,
                project.getOrganizationId(), project.getId(), environment.getId());
        Map<String, Object> trace = debugTrace("Human handoff failed: " + e.getMessage());
        recorder.publish(conversation.getId(), "failed", List.of(trace), Map.of("handoffId", handoff.getId().toString(), "status", "FAILED"));
        return List.of(trace);
    }

    // ---------------------------------------------------------------------------------------------
    // End from the user's side
    // ---------------------------------------------------------------------------------------------

    private List<Map<String, Object>> endFromUser(ConversationHandoffEntity handoff, String reason) {
        return recorder.traceHandoff(HandoffTracing.END, handoff, op -> {
            op.attr(HandoffTracing.EVENT_TYPE, reason);
            List<Map<String, Object>> traces = endFromUserTraced(handoff, reason, op);
            op.output(HandoffTransitions.RESUMED_MESSAGE);
            return traces;
        });
    }

    private List<Map<String, Object>> endFromUserTraced(ConversationHandoffEntity handoff, String reason, HandoffTracing.Op op) {
        HandoffIntegrationEntity integration = integrationOf(handoff);
        if (integration != null && handoff.getExternalConversationId() != null) {
            try {
                dispatcher.endConversation(integration, handoff.getExternalConversationId(), handoff.getConversationId(),
                        handoff.getId());
            } catch (HandoffCallException e) {
                // Ending locally anyway: the user asked for the AI back.
                op.event("handoff.end_call_failed", Map.of("error", String.valueOf(e.getMessage()),
                        "http.response.status_code", e.status() == null ? "" : String.valueOf(e.status())));
                handoff.setLastError(truncate(e.getMessage(), 2000));
                recorder.recordEvent(handoff, "relay_failed", Map.of("error", String.valueOf(e.getMessage()), "operation", "end"));
            }
        }
        return transitions.markEnded(handoff, reason, null);
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    Optional<ConversationHandoffEntity> liveHandoff(UUID conversationId) {
        return handoffRepository.findFirstByConversationIdAndStatusInOrderByRequestedAtDesc(conversationId, LIVE);
    }

    private void requireConfiguredOrLive(UUID projectId, UUID conversationId) {
        if (!isConfigured(projectId) && !isHandedOver(conversationId)) {
            throw new HandoffNotConfiguredException("This project has no enabled human handoff integration.");
        }
    }

    private HandoffIntegrationEntity integrationOf(ConversationHandoffEntity handoff) {
        if (handoff.getIntegrationId() == null) {
            return null;
        }
        try {
            return integrations.require(handoff.getProjectId(), handoff.getIntegrationId());
        } catch (NoSuchElementException e) {
            return null;
        }
    }

    private UUID projectIdOf(ConversationEntity conversation) {
        return environmentRepository.findById(conversation.getEnvironmentId()).map(EnvironmentEntity::getProjectId).orElse(null);
    }

    private HandoffView view(ConversationHandoffEntity h) {
        return new HandoffView(h.getId(), h.getConversationId(), h.getIntegrationId(), h.getExternalConversationId(),
                h.getStatus(), h.getTriggerSource(), h.getQueueId(), h.getReason(), h.getSummary(),
                h.getAgentName() == null && h.getAgentExternalId() == null ? null : agentMap(h),
                h.getEndReason(), h.getLastError(), h.getRequestedAt(), h.getStartedAt(), h.getEndedAt());
    }

    private static List<RuntimeFileRef> files(JsonNode payload) {
        List<RuntimeFileRef> out = new ArrayList<>();
        JsonNode files = payload.path("files");
        if (files.isArray()) {
            for (JsonNode f : files) {
                out.add(fileRef(f));
            }
        } else if (payload.path("file").isObject()) {
            out.add(fileRef(payload.get("file")));
        }
        out.removeIf(f -> f.url() == null || f.url().isBlank());
        if (out.isEmpty()) {
            throw new IllegalArgumentException("live-agent-handoff file_upload needs payload.files[] with a url.");
        }
        for (RuntimeFileRef f : out) {
            if (!f.url().matches("(?i)^https?://.+")) {
                throw new IllegalArgumentException("live-agent-handoff file_upload: file urls must be http(s).");
            }
        }
        return out;
    }
}
