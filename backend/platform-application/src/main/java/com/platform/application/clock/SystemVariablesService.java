package com.platform.application.clock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.config.SystemVariablesProperties;
import com.platform.domain.SystemVariables;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Computes the read-only {@code system.*} namespace ({@link SystemVariables}) from the
 * {@link ConversationClock}. Never cached and never written to {@code conversation_state}: every
 * call reads the clock again, which is what makes the values fresh per message (prompt
 * templates, via {@code AgentAssemblerImpl}), per tool call (HTTP/JS tools and {@code SYSTEM} param
 * bindings, via {@code ToolVariablesPortImpl.loadSystemVariables}) and per function run
 * ({@code FunctionRunner}).
 *
 * <p><b>Time zone</b>: state key {@code timezone} when it holds a valid IANA zone id (e.g. seeded
 * by the client at start), else {@code platform.system-variables.default-timezone} (default
 * {@code UTC}). There is no per-environment or per-agent time zone setting today.
 * <b>Locale</b>: state key {@code locale} when it is a non-blank string, else {@code null}.
 * <b>Turn</b>: number of user turns the AI has received — user messages, excluding messages relayed
 * to a human agent during a handoff. {@code ChatExecutionService.streamTurn} persists the user
 * message before the agent is assembled, so it is the 1-based number of the turn in progress during
 * that turn (prompt and tool calls alike), and 0 before the first one. One row per user message:
 * agent hops/transfers or delegations inside a turn never change it.
 */
@Service
public class SystemVariablesService {

    private static final Logger log = LoggerFactory.getLogger(SystemVariablesService.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final ConversationClock clock;
    private final ConversationRepository conversationRepository;
    private final ConversationStateRepository conversationStateRepository;
    private final ConversationMessageRepository messageRepository;
    private final ObjectMapper objectMapper;
    private final ZoneId defaultZone;

    public SystemVariablesService(
            ConversationClock clock,
            ConversationRepository conversationRepository,
            ConversationStateRepository conversationStateRepository,
            ConversationMessageRepository messageRepository,
            ObjectMapper objectMapper,
            SystemVariablesProperties properties) {
        this.clock = clock;
        this.conversationRepository = conversationRepository;
        this.conversationStateRepository = conversationStateRepository;
        this.messageRepository = messageRepository;
        this.objectMapper = objectMapper;
        this.defaultZone = parseZone(properties.defaultTimezone(), ZoneOffset.UTC);
    }

    /** {@code {values, clock}} — the body of {@code GET /api/v1/conversations/{id}/system-variables}. */
    public record SystemVariablesView(ObjectNode values, ObjectNode clock) {
    }

    /** Fresh values; {@code conversationId} may be null (wall clock, no conversation fields). */
    public ObjectNode compute(UUID conversationId, UUID environmentId) {
        ConversationEntity conversation = conversationId == null ? null
                : conversationRepository.findById(conversationId).orElse(null);
        return compute(conversation, conversationId, environmentId);
    }

    /** The endpoint view; 404 ({@link NoSuchElementException}) for an unknown conversation. */
    public SystemVariablesView view(UUID conversationId) {
        ConversationEntity conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found: " + conversationId));
        ObjectNode values = compute(conversation, conversationId, conversation.getEnvironmentId());
        ConversationClock.ClockInfo info = clock.describe(conversation);
        ObjectNode clockNode = objectMapper.createObjectNode();
        clockNode.put("mode", info.mode());
        clockNode.put("pinned", info.pinned());
        clockNode.put("frozen", info.frozen());
        putInstant(clockNode, "override", info.override());
        putInstant(clockNode, "now", info.now());
        putInstant(clockNode, "wallNow", info.wallNow());
        putInstant(clockNode, "createdAt", info.createdAt());
        clockNode.put("timezone", values.path(SystemVariables.VF_TIMEZONE).asText());
        return new SystemVariablesView(values, clockNode);
    }

    private ObjectNode compute(ConversationEntity conversation, UUID conversationId, UUID environmentId) {
        Instant now = clock.now(conversation);
        UUID effectiveConversationId = conversation != null ? conversation.getId() : conversationId;
        UUID effectiveEnvironmentId = environmentId != null ? environmentId
                : conversation != null ? conversation.getEnvironmentId() : null;
        ZoneId zone = defaultZone;
        String locale = null;
        long turn = 0;
        if (conversation != null) {
            JsonNode tz = stateValue(conversation.getId(), SystemVariables.STATE_TIMEZONE_KEY);
            if (tz != null && tz.isTextual()) {
                zone = parseZone(tz.textValue(), zone);
            }
            JsonNode loc = stateValue(conversation.getId(), SystemVariables.STATE_LOCALE_KEY);
            if (loc != null && loc.isTextual() && !loc.textValue().isBlank()) {
                locale = loc.textValue().trim();
            }
            turn = messageRepository.countUserTurns(conversation.getId());
        }
        return build(now, zone, effectiveConversationId, effectiveEnvironmentId, turn, locale,
                conversation != null && (conversation.getClockOverride() != null || conversation.isClockFrozen()));
    }

    /** Pure value builder (unit-testable). */
    ObjectNode build(Instant now, ZoneId zone, UUID conversationId, UUID environmentId, long turn, String locale,
                     boolean clockPinned) {
        ZonedDateTime local = now.atZone(zone).truncatedTo(ChronoUnit.SECONDS);
        ObjectNode values = objectMapper.createObjectNode();
        values.put(SystemVariables.VF_NOW, local.toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        values.put(SystemVariables.VF_NOW_UTC, now.truncatedTo(ChronoUnit.SECONDS).toString());
        values.put(SystemVariables.VF_DATE, local.toLocalDate().toString());
        values.put(SystemVariables.VF_TIME, local.toLocalTime().format(TIME));
        values.put(SystemVariables.VF_WEEKDAY, local.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH));
        values.put(SystemVariables.VF_TIMEZONE, zone.getId());
        values.put(SystemVariables.VF_EPOCH_MS, now.toEpochMilli());
        putUuid(values, SystemVariables.CONVERSATION_ID, conversationId);
        putUuid(values, SystemVariables.ENVIRONMENT_ID, environmentId);
        values.put(SystemVariables.TURN, turn);
        if (locale == null) {
            values.putNull(SystemVariables.LOCALE);
        } else {
            values.put(SystemVariables.LOCALE, locale);
        }
        values.put(SystemVariables.CLOCK_PINNED, clockPinned);
        return values;
    }

    private JsonNode stateValue(UUID conversationId, String key) {
        return conversationStateRepository.findById(new ConversationStateId(conversationId, key))
                .map(ConversationStateEntity::getValue)
                .orElse(null);
    }

    static ZoneId parseZone(String id, ZoneId fallback) {
        if (id == null || id.isBlank()) {
            return fallback;
        }
        try {
            return ZoneId.of(id.trim());
        } catch (DateTimeException e) {
            log.debug("Ignoring invalid time zone id '{}'", id);
            return fallback;
        }
    }

    private static void putUuid(ObjectNode node, String key, UUID value) {
        if (value == null) {
            node.putNull(key);
        } else {
            node.put(key, value.toString());
        }
    }

    private static void putInstant(ObjectNode node, String key, Instant value) {
        if (value == null) {
            node.putNull(key);
        } else {
            node.put(key, value.toString());
        }
    }
}
