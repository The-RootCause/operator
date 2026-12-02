package com.platform.application.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.clock.ReservedClockKeys;
import com.platform.application.environment.StateVariableService;
import com.platform.application.environment.StateVariableSummary;
import com.platform.application.validation.InvalidFieldException;
import com.platform.application.variables.ToolVariablesPortImpl;
import com.platform.domain.SystemVariables;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Caller-supplied conversation state ({@code {{state.*}}}): validation of an initial state given
 * at conversation start ({@code POST .../conversations} {@code state}, Voiceflow interact
 * {@code state.variables}), and the read/merge API behind {@code GET}/{@code PATCH
 * /api/v1/conversations/{id}/state}.
 *
 * <p><b>Validation</b> ({@link #validate}): the value must be a JSON object; every key must match
 * the template grammar's identifier ({@code [a-zA-Z_][a-zA-Z0-9_]*}, ≤ {@value #MAX_KEY_LENGTH}
 * chars — the same rule {@code VariableResolver} uses for a {@code {{state.x}}} path segment, so a
 * key that can't be referenced is rejected rather than stored); a key declared in the environment's
 * {@code state_variable_declarations} must carry a value of the declared type (STRING/NUMBER/
 * BOOLEAN/OBJECT/ARRAY). Undeclared keys are accepted — a JS tool's {@code state.set} can already
 * write any key — but a single request is capped at {@value #MAX_KEYS} keys and
 * {@value #MAX_BYTES} bytes of serialized JSON. A JSON {@code null} value means "no value": it
 * suppresses a declared default at start and removes the key on a merge. Every failure is an
 * {@link InvalidFieldException} (400 with {@code field}).
 *
 * <p><b>Writes</b> go through {@link ToolVariablesPortImpl} — the same path a JS tool's
 * {@code state.set} takes — so each changed key becomes a {@code STATE_UPDATE} trace row on the
 * conversation's timeline (with a real before value) plus an OTel span event; an API-initiated
 * merge is additionally audit-logged as {@code conversation.state.update}. The merge's actor id is
 * also stamped on each trace payload ({@code "actor"}), e.g. {@code runtime:<keyPrefix>} for the
 * runtime transcript state API.
 */
@Service
public class ConversationStateService {

    public static final int MAX_KEYS = 100;
    public static final int MAX_BYTES = 64 * 1024;
    public static final int MAX_KEY_LENGTH = 128;
    private static final Pattern KEY_PATTERN = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]*");

    private final StateVariableService stateVariableService;
    private final ConversationStateRepository conversationStateRepository;
    private final ConversationRepository conversationRepository;
    private final AgentRepository agentRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final ToolVariablesPortImpl toolVariablesPort;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public ConversationStateService(
            StateVariableService stateVariableService,
            ConversationStateRepository conversationStateRepository,
            ConversationRepository conversationRepository,
            AgentRepository agentRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            ToolVariablesPortImpl toolVariablesPort,
            AuditService auditService,
            ObjectMapper objectMapper) {
        this.stateVariableService = stateVariableService;
        this.conversationStateRepository = conversationStateRepository;
        this.conversationRepository = conversationRepository;
        this.agentRepository = agentRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.toolVariablesPort = toolVariablesPort;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** {@link #validate} against the environment {@code agentId} lives in. */
    public Map<String, JsonNode> validateForAgent(UUID agentId, JsonNode state, String field) {
        if (state == null || state.isNull() || state.isMissingNode()) {
            return Map.of();
        }
        AgentEntity agent = agentRepository.findById(agentId)
                .orElseThrow(() -> new IllegalArgumentException("Agent not found: " + agentId));
        return validate(agent.getEnvironmentId(), state, field);
    }

    /** {@link #validate} against the environment conversation {@code conversationId} lives in. */
    public Map<String, JsonNode> validateForConversation(UUID conversationId, JsonNode state, String field) {
        ConversationEntity conversation = requireConversation(conversationId);
        return validate(conversation.getEnvironmentId(), state, field);
    }

    /** {@link #merge} by an authenticated platform user (the {@code PATCH .../state} API). */
    public Map<String, JsonNode> mergeAsUser(UUID conversationId, Map<String, JsonNode> entries, String principalId) {
        return merge(conversationId, entries, ActorType.USER, principalId);
    }

    /**
     * Validates a caller-supplied {@code {key: value}} object (see class javadoc for the rules).
     *
     * @param field the request-body path of {@code state}, used for the 400's {@code field}
     *              ({@code "state"} for the platform API, {@code "state.variables"} for Voiceflow);
     *              a per-key error reports {@code field + "." + key}
     * @return the validated entries in request order; empty for a {@code null}/absent state
     */
    public Map<String, JsonNode> validate(UUID environmentId, JsonNode state, String field) {
        if (state == null || state.isNull() || state.isMissingNode()) {
            return Map.of();
        }
        if (!state.isObject()) {
            throw new InvalidFieldException(field, field + " must be a JSON object of {key: value}.");
        }
        if (state.size() > MAX_KEYS) {
            throw new InvalidFieldException(field,
                    field + " has " + state.size() + " keys; at most " + MAX_KEYS + " are allowed per request.");
        }
        int bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(state).length;
        } catch (JsonProcessingException e) {
            throw new InvalidFieldException(field, field + " is not serializable JSON.");
        }
        if (bytes > MAX_BYTES) {
            throw new InvalidFieldException(field,
                    field + " is " + bytes + " bytes; at most " + MAX_BYTES + " bytes are allowed per request.");
        }
        Map<String, String> declaredTypes = stateVariableService.listByEnvironment(environmentId).stream()
                .collect(Collectors.toMap(StateVariableSummary::key, StateVariableSummary::type, (a, b) -> a));
        Map<String, JsonNode> validated = new LinkedHashMap<>();
        var fields = state.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if (key.length() > MAX_KEY_LENGTH || !KEY_PATTERN.matcher(key).matches()) {
                throw new InvalidFieldException(field + "." + key,
                        "State key '" + key + "' is invalid: use letters, digits and underscores, not starting with a"
                                + " digit (at most " + MAX_KEY_LENGTH + " characters).");
            }
            if (SystemVariables.isReservedStateKey(key)) {
                // The replay clock pin lives on the conversation, not in state, and is only
                // settable at creation (native start clockOverride/clockFrozen, or the runtime
                // creation APIs, which strip these keys before calling validate).
                throw ReservedClockKeys.notAtCreation(field + "." + key);
            }
            String declaredType = declaredTypes.get(key);
            if (declaredType != null && !value.isNull() && !matchesType(declaredType, value)) {
                throw new InvalidFieldException(field + "." + key,
                        "State key '" + key + "' is declared as " + declaredType + " but got " + describe(value) + ".");
            }
            validated.put(key, value);
        }
        return validated;
    }

    /** Current {@code conversation_state} as a key-sorted map. */
    public Map<String, JsonNode> getState(UUID conversationId) {
        requireConversation(conversationId);
        return readState(conversationId);
    }

    /** {@link #getState} as a JSON object (for a response body). */
    public ObjectNode toJson(Map<String, JsonNode> state) {
        ObjectNode node = objectMapper.createObjectNode();
        state.forEach(node::set);
        return node;
    }

    /**
     * Merges already-{@link #validate validated} entries into a conversation's state: a non-null
     * value is set (overwriting), a {@code null} removes the key; keys not mentioned are untouched.
     * Each real change is a {@code STATE_UPDATE} timeline row (via {@link ToolVariablesPortImpl});
     * the whole merge is one {@code conversation.state.update} audit row.
     *
     * @return the effective state after the merge
     */
    public Map<String, JsonNode> merge(UUID conversationId, Map<String, JsonNode> entries,
                                       ActorType actorType, String actorId) {
        ConversationEntity conversation = requireConversation(conversationId);
        if (entries == null || entries.isEmpty()) {
            return readState(conversationId);
        }
        Map<String, JsonNode> before = readState(conversationId);
        Map<String, JsonNode> writes = new LinkedHashMap<>();
        List<String> deletes = new ArrayList<>();
        entries.forEach((key, value) -> {
            if (value == null || value.isNull()) {
                deletes.add(key);
            } else if (!value.equals(before.get(key))) {
                writes.put(key, value);
            }
        });
        toolVariablesPort.saveConversationState(conversationId, writes, actorId);
        toolVariablesPort.deleteConversationState(conversationId, deletes, actorId);
        Map<String, JsonNode> after = readState(conversationId);

        UUID[] scope = resolveOrgAndProject(conversation.getEnvironmentId());
        auditService.record(actorType, actorId, "conversation.state.update", "conversation", conversationId,
                toJson(before), toJson(after), null, null, scope[0], scope[1], conversation.getEnvironmentId());
        return after;
    }

    /**
     * The environment's declared defaults ({@code state_variable_declarations.default_value},
     * non-null ones only), key-sorted — what a brand-new conversation's state starts as.
     */
    public Map<String, JsonNode> declaredDefaults(UUID environmentId) {
        return stateVariableService.listByEnvironment(environmentId).stream()
                .filter(declaration -> declaration.defaultValue() != null && !declaration.defaultValue().isNull())
                .sorted(Comparator.comparing(StateVariableSummary::key))
                .collect(Collectors.toMap(StateVariableSummary::key, StateVariableSummary::defaultValue,
                        (a, b) -> a, LinkedHashMap::new));
    }

    private ConversationEntity requireConversation(UUID conversationId) {
        return conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found: " + conversationId));
    }

    private Map<String, JsonNode> readState(UUID conversationId) {
        return conversationStateRepository.findById_ConversationId(conversationId).stream()
                .sorted(Comparator.comparing(entity -> entity.getId().getKey()))
                .collect(Collectors.toMap(entity -> entity.getId().getKey(),
                        entity -> entity.getValue() == null ? objectMapper.nullNode() : entity.getValue(),
                        (a, b) -> a, LinkedHashMap::new));
    }

    private UUID[] resolveOrgAndProject(UUID environmentId) {
        return environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .flatMap(projectRepository::findById)
                .map(project -> new UUID[] {project.getOrganizationId(), project.getId()})
                .orElse(new UUID[] {null, null});
    }

    static boolean matchesType(String declaredType, JsonNode value) {
        return switch (declaredType) {
            case "STRING" -> value.isTextual();
            case "NUMBER" -> value.isNumber();
            case "BOOLEAN" -> value.isBoolean();
            case "OBJECT" -> value.isObject();
            case "ARRAY" -> value.isArray();
            default -> true;
        };
    }

    private static String describe(JsonNode value) {
        return switch (value.getNodeType()) {
            case STRING -> "a string";
            case NUMBER -> "a number";
            case BOOLEAN -> "a boolean";
            case OBJECT -> "an object";
            case ARRAY -> "an array";
            default -> value.getNodeType().name().toLowerCase();
        };
    }
}
