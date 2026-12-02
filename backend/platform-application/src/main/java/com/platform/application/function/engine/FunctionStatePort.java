package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

/** Transcript state merges ({@code set_state} steps). */
public interface FunctionStatePort {

    /** Returns the full merged state; throws IllegalArgumentException (user-safe message) on validation failure. */
    JsonNode merge(UUID conversationId, UUID environmentId, JsonNode values, String actor);
}
