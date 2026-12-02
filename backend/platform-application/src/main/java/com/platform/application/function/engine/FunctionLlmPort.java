package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;

/** Model calls for {@code llm} steps. Implementations may throw; the engine records a sanitized FAILED step. */
public interface FunctionLlmPort {

    /** {@code role} is one of {@code system|user|assistant}. */
    record Message(String role, String text) {}

    /**
     * @param jsonSchema nullable; when set the adapter may use a native JSON-schema response format.
     *                   The engine validates the reply itself either way.
     */
    record Request(UUID environmentId, String modelConfigRef, List<Message> messages, Double temperature,
                   Integer maxTokens, JsonNode jsonSchema, String stepId) {}

    /** Token counts may be null when the provider does not report them. */
    record Response(String text, Integer inputTokens, Integer outputTokens, String modelName) {}

    Response complete(Request request);
}
