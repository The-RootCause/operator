package com.platform.application.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.runtime.RuntimeFileRef;
import com.platform.persistence.jpa.entity.ConversationHandoffEntity;
import com.platform.persistence.jpa.entity.HandoffIntegrationEntity;
import com.platform.persistence.jpa.repository.ConversationHandoffRepository;
import com.platform.persistence.jpa.repository.HandoffIntegrationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Inbound half of the custom-handoff contract: {@code POST /handoff/webhook/custom} with
 * {@code {"projectId", "events": [{id, conversationId, timestamp, type, agent, text, file, message}]}}.
 *
 * <p><b>Authentication</b> (either is enough; checked against every handoff integration of
 * {@code projectId}, so a secret only ever authenticates its own project):
 * <ol>
 *   <li>{@code Authorization: Bearer <inbound secret>} (constant-time compare), or</li>
 *   <li>Voiceflow's signature scheme: {@code X-Signature-Timestamp: <unix seconds>} (±300 s) and
 *       {@code X-Signature: primary=<base64 HMAC-SHA256(secret, timestamp + body)>} (an optional
 *       {@code secondary=<digest>} is accepted too). {@code body} is the raw request body; the
 *       compact re-serialization of the parsed JSON is accepted as well (Voiceflow signs
 *       {@code JSON.stringify(body)}).</li>
 * </ol>
 *
 * <p><b>Responses</b> (Voiceflow's): 200 {@code {"success": true}}; 400 invalid envelope/event
 * (nothing applied: the whole batch is validated first); 401 no valid credential; 404 unknown
 * {@code projectId} (no integration) or every event references an unknown/inactive conversation.
 * Events whose {@code id} starts with {@code vf_} are ignored (reserved for our outbound messages).
 *
 * <p><b>Idempotent</b> by event {@code id}: {@code handoff_inbound_events (integration_id, event_id)}
 * is inserted with {@code ON CONFLICT DO NOTHING}; a duplicate is skipped (counted as applied).
 */
@Service
public class HandoffInboundWebhookService {

    private static final Logger log = LoggerFactory.getLogger(HandoffInboundWebhookService.class);
    static final long SIGNATURE_TOLERANCE_SECONDS = 300;
    static final int MAX_EVENTS = 50;

    /** HTTP status + body to return. */
    public record InboundResult(int status, Map<String, Object> body) {
        static InboundResult ok(int applied, int duplicates, int skipped) {
            return new InboundResult(200, Map.of("success", true, "applied", applied, "duplicates", duplicates,
                    "skipped", skipped));
        }

        static InboundResult error(int status, String code, String message) {
            return new InboundResult(status, Map.of("success", false, "error", Map.of("code", code, "message", message)));
        }
    }

    private final HandoffIntegrationRepository integrationRepository;
    private final HandoffIntegrationService integrationService;
    private final ConversationHandoffRepository handoffRepository;
    private final HandoffRecorder recorder;
    private final HandoffTransitions transitions;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public HandoffInboundWebhookService(HandoffIntegrationRepository integrationRepository,
                                        HandoffIntegrationService integrationService,
                                        ConversationHandoffRepository handoffRepository,
                                        HandoffRecorder recorder, HandoffTransitions transitions,
                                        JdbcTemplate jdbcTemplate,
                                        ObjectMapper objectMapper) {
        this.integrationRepository = integrationRepository;
        this.integrationService = integrationService;
        this.handoffRepository = handoffRepository;
        this.recorder = recorder;
        this.transitions = transitions;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public InboundResult handle(String rawBody, String authorization, String signature, String signatureTimestamp) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody == null ? "" : rawBody);
        } catch (Exception e) {
            return InboundResult.error(400, "invalid_request", "The body is not valid JSON.");
        }
        if (root == null || !root.isObject()) {
            return InboundResult.error(400, "invalid_request", "The body must be a JSON object.");
        }
        String projectIdText = HandoffSupport.textOrNull(root.get("projectId"));
        if (projectIdText == null) {
            return InboundResult.error(400, "invalid_request", "projectId is required.");
        }
        JsonNode events = root.get("events");
        if (events == null || !events.isArray() || events.isEmpty() || events.size() > MAX_EVENTS) {
            return InboundResult.error(400, "invalid_request", "events must be an array of 1-" + MAX_EVENTS + " events.");
        }
        UUID projectId;
        try {
            projectId = UUID.fromString(projectIdText);
        } catch (IllegalArgumentException e) {
            return InboundResult.error(404, "not_found", "Unknown projectId.");
        }
        List<HandoffIntegrationEntity> candidates = integrationRepository.findByProjectIdOrderByCreatedAtAsc(projectId);
        if (candidates.isEmpty()) {
            return InboundResult.error(404, "not_found", "Unknown projectId.");
        }
        String reserialized = root.toString();
        HandoffIntegrationEntity integration = candidates.stream()
                .filter(c -> authenticates(integrationService.inboundSecret(c), rawBody, reserialized, authorization,
                        signature, signatureTimestamp))
                .findFirst()
                .orElse(null);
        if (integration == null) {
            return InboundResult.error(401, "unauthorized", "Missing or invalid handoff webhook credentials.");
        }

        // Validate the whole batch before applying anything.
        for (int i = 0; i < events.size(); i++) {
            String problem = validate(events.get(i));
            if (problem != null) {
                return InboundResult.error(400, "invalid_request", "events[" + i + "]: " + problem);
            }
        }

        int applied = 0;
        int duplicates = 0;
        int skipped = 0;
        int unknown = 0;
        for (JsonNode event : events) {
            String id = event.get("id").asText();
            if (id.startsWith("vf_")) {
                skipped++;
                continue;
            }
            Optional<ConversationHandoffEntity> handoff = handoffRepository
                    .findFirstByIntegrationIdAndExternalConversationIdOrderByRequestedAtDesc(
                            integration.getId(), event.get("conversationId").asText())
                    .filter(h -> h.getProjectId().equals(projectId));
            if (handoff.isEmpty()) {
                unknown++;
                continue;
            }
            Integer seen = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM handoff_inbound_events WHERE integration_id = ? AND event_id = ?",
                    Integer.class, integration.getId(), truncate(id, 255));
            if (seen != null && seen > 0) {
                duplicates++;
                continue;
            }
            if (!HumanHandoffService.LIVE.contains(handoff.get().getStatus())) {
                unknown++;
                continue;
            }
            int inserted = jdbcTemplate.update(
                    "INSERT INTO handoff_inbound_events (integration_id, event_id, event_type, received_at) "
                            + "VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                    integration.getId(), truncate(id, 255), truncate(event.get("type").asText(), 64),
                    Timestamp.from(Instant.now()));
            if (inserted == 0) {
                duplicates++;
                continue;
            }
            try {
                apply(handoff.get(), event);
                applied++;
            } catch (RuntimeException e) {
                // Let the service retry this event: forget the dedupe row.
                jdbcTemplate.update("DELETE FROM handoff_inbound_events WHERE integration_id = ? AND event_id = ?",
                        integration.getId(), truncate(id, 255));
                log.error("Handoff inbound event {} failed", id, e);
                return InboundResult.error(400, "internal", "Processing failed for event " + id + ".");
            }
        }
        if (applied == 0 && duplicates == 0 && unknown > 0) {
            return InboundResult.error(404, "not_found", "No event references a known active conversation.");
        }
        return InboundResult.ok(applied, duplicates, skipped + unknown);
    }

    /**
     * Applies one validated event inside a {@code handoff.inbound} span (its own trace: inbound events
     * aren't part of an LLM turn), with the event type/id, the human agent and the resulting status;
     * the agent's message text (or the join/end notice, or the file name) is {@code output.value}.
     */
    private void apply(ConversationHandoffEntity handoff, JsonNode event) {
        String type = event.get("type").asText();
        recorder.traceHandoff(HandoffTracing.INBOUND, handoff, op -> {
            op.attr(HandoffTracing.EVENT_TYPE, type).attr(HandoffTracing.EVENT_ID, event.path("id").asText(null));
            JsonNode agent = event.get("agent");
            if (agent != null && agent.isObject()) {
                op.attr(HandoffTracing.HUMAN_AGENT_NAME, HandoffSupport.textOrNull(agent.get("name")));
                op.attr(HandoffTracing.HUMAN_AGENT_ID, HandoffSupport.textOrNull(agent.get("id")));
            }
            applyEvent(handoff, event, type);
            String text = HandoffSupport.textOrNull(event.get("text"));
            if (text == null) {
                text = HandoffSupport.textOrNull(event.get("message"));
            }
            JsonNode file = event.get("file");
            if (file != null && file.isObject()) {
                String mime = HandoffSupport.textOrNull(file.has("mimeType") ? file.get("mimeType") : file.get("contentType"));
                op.attr("handoff.file.mime_type", mime);
                if (text == null) {
                    text = HandoffSupport.textOrNull(file.has("filename") ? file.get("filename") : file.get("name"));
                }
            }
            op.output(text);
            return null;
        });
    }

    private void applyEvent(ConversationHandoffEntity handoff, JsonNode event, String type) {
        JsonNode agent = event.get("agent");
        switch (type) {
            case "agent.joined" -> transitions.agentJoined(handoff, agent, HandoffSupport.textOrNull(event.get("message")));
            case "message.received" -> transitions.agentMessage(handoff, agent, event.get("text").asText());
            case "file.received" -> transitions.agentFile(handoff, agent, HandoffSupport.fileRef(event.get("file")),
                    HandoffSupport.textOrNull(event.get("text")));
            case "conversation.ended" -> transitions.serviceEnded(handoff, HandoffSupport.textOrNull(event.get("message")));
            default -> throw new IllegalStateException("unreachable: validated type " + type);
        }
    }

    /** @return a problem description, or null when the event is valid. */
    static String validate(JsonNode event) {
        if (event == null || !event.isObject()) {
            return "must be an object";
        }
        for (String field : List.of("id", "conversationId", "timestamp", "type")) {
            if (HandoffSupport.textOrNull(event.get(field)) == null) {
                return field + " is required";
            }
        }
        String type = event.get("type").asText();
        switch (type) {
            case "agent.joined", "message.received", "file.received" -> {
                JsonNode agent = event.get("agent");
                if (agent == null || !agent.isObject() || HandoffSupport.textOrNull(agent.get("name")) == null) {
                    return "agent.name is required for " + type;
                }
                if (type.equals("message.received") && HandoffSupport.textOrNull(event.get("text")) == null) {
                    return "text is required for message.received";
                }
                if (type.equals("file.received")) {
                    JsonNode file = event.get("file");
                    String url = file == null || !file.isObject() ? null : HandoffSupport.textOrNull(file.get("url"));
                    if (url == null) {
                        return "file.url is required for file.received";
                    }
                    if (!url.matches("(?i)^https?://[^\\s]+$")) {
                        return "file.url must be an http(s) URL";
                    }
                    if (file.has("size") && !file.get("size").isNull()
                            && !(file.get("size").canConvertToLong() && file.get("size").asLong() > 0)) {
                        return "file.size must be a positive integer";
                    }
                }
            }
            case "conversation.ended" -> {
                // message optional
            }
            default -> {
                return "unsupported type " + type
                        + " (expected agent.joined, message.received, file.received or conversation.ended)";
            }
        }
        return null;
    }

    static boolean authenticates(String secret, String rawBody, String reserialized, String authorization,
                                 String signature, String signatureTimestamp) {
        if (secret == null || secret.isBlank()) {
            return false;
        }
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String presented = authorization.substring(7).trim();
            if (constantTimeEquals(presented, secret)) {
                return true;
            }
        }
        if (signature == null || signatureTimestamp == null) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(signatureTimestamp.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(Instant.now().getEpochSecond() - ts) > SIGNATURE_TOLERANCE_SECONDS) {
            return false;
        }
        List<String> digests = new ArrayList<>();
        for (String part : signature.trim().split("\\s+")) {
            int eq = part.indexOf('=');
            if (eq > 0 && (part.startsWith("primary=") || part.startsWith("secondary="))) {
                digests.add(part.substring(eq + 1));
            }
        }
        for (String body : new String[]{rawBody, reserialized}) {
            if (body == null) {
                continue;
            }
            String expected = hmacBase64(secret, signatureTimestamp.trim() + body);
            for (String digest : digests) {
                if (constantTimeEquals(digest, expected)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static String hmacBase64(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
