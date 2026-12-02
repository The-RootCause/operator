package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.langchain4j.variables.ToolVariablesPort;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Trivial in-memory {@link ToolVariablesPort} stand-in for tests — no persistence module on this
 * module's compile classpath (by design, see this module's CLAUDE.md), so a real implementation
 * can't live here; this fixture plays that role instead. */
final class InMemoryToolVariablesPort implements ToolVariablesPort {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JsonNode vars;
    private final JsonNode initialState;
    private final java.util.Set<String> secretKeys;
    final Map<UUID, Map<String, JsonNode>> savedWrites = new HashMap<>();

    InMemoryToolVariablesPort(JsonNode vars, JsonNode initialState) {
        this(vars, initialState, java.util.Set.of());
    }

    /** {@code secretKeys}: which {@code vars} keys behave like {@code is_secret} rows. */
    InMemoryToolVariablesPort(JsonNode vars, JsonNode initialState, java.util.Set<String> secretKeys) {
        this.vars = vars;
        this.initialState = initialState;
        this.secretKeys = secretKeys;
    }

    static InMemoryToolVariablesPort empty() {
        ObjectMapper mapper = new ObjectMapper();
        return new InMemoryToolVariablesPort(mapper.createObjectNode(), mapper.createObjectNode());
    }

    @Override
    public JsonNode loadEnvironmentVariables(UUID environmentId) {
        return environmentId == null ? objectMapper.createObjectNode() : vars;
    }

    @Override
    public Map<String, String> loadSecretEnvironmentVariables(UUID environmentId) {
        Map<String, String> secrets = new java.util.LinkedHashMap<>();
        if (environmentId != null) {
            for (String key : secretKeys) {
                JsonNode value = vars.get(key);
                if (value != null && !value.isNull()) {
                    secrets.put(key, value.asText());
                }
            }
        }
        return secrets;
    }

    @Override
    public JsonNode loadConversationState(UUID conversationId) {
        return conversationId == null ? objectMapper.createObjectNode() : initialState;
    }

    @Override
    public void saveConversationState(UUID conversationId, Map<String, JsonNode> writes) {
        if (conversationId == null || writes.isEmpty()) {
            return;
        }
        savedWrites.computeIfAbsent(conversationId, id -> new HashMap<>()).putAll(writes);
    }
}
