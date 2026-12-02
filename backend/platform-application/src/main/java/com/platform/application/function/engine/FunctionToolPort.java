package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

/** Invokes an existing environment tool by slug ({@code call_tool} steps). Throws on failure. */
public interface FunctionToolPort {

    JsonNode call(UUID environmentId, UUID conversationId, String toolSlug, JsonNode args);
}
