package com.platform.application.compat;

import java.util.Map;

/**
 * One entry of the bare JSON array {@code POST /state/user/{userId}/interact} returns - mirrors
 * Voiceflow's real general-runtime {@code interact} response shape (confirmed against
 * {@code github.com/voiceflow/api-examples/blob/master/nodeJS/index.js}: the response body itself
 * IS the traces array, not `{"traces": [...]}`). Only a subset of Voiceflow's real trace types is
 * produced here - see {@link VoiceflowCompatService} class javadoc for exactly which.
 */
public record VoiceflowTrace(String type, Map<String, Object> payload) {
}
