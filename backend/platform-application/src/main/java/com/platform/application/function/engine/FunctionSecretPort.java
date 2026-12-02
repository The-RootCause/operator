package com.platform.application.function.engine;

import java.util.Optional;
import java.util.UUID;

/** Resolves {@code secrets.<KEY>} references (only inside webhook url/headers/body and call_tool args). */
public interface FunctionSecretPort {

    Optional<String> resolve(UUID environmentId, String key);
}
