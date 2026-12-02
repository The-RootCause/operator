package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

/**
 * Everything one run needs.
 *
 * @param conversationId nullable
 * @param transcript     nullable: {@code {id, environmentId, status, startedAt, messages:[{role,content,createdAt}], text}};
 *                       the engine truncates {@code text} from the start to {@code maxTranscriptChars}
 * @param state          object, may be empty (null = empty)
 * @param params         raw caller params (nullable); validated, defaults applied
 * @param triggerType    manual|transcript.ended|transcript.timeout|handoff.ended
 * @param triggerReason  nullable
 * @param dryRun         test mode: set_state/webhook/call_tool return DRY with output = rendered input, unless sideEffects
 * @param actor          passed to the state port
 * @param system         the read-only {@code system.*} variables, computed fresh for this run from the
 *                       conversation clock (null = {@code {}}); exposed as context field {@code system}
 */
public record FunctionRunInput(
        JsonNode definition,
        UUID environmentId,
        UUID conversationId,
        JsonNode transcript,
        JsonNode state,
        JsonNode params,
        String triggerType,
        String triggerReason,
        boolean dryRun,
        boolean sideEffects,
        String actor,
        JsonNode system) {

    /** Without system variables (the context gets an empty {@code system} object). */
    public FunctionRunInput(JsonNode definition, UUID environmentId, UUID conversationId, JsonNode transcript,
                            JsonNode state, JsonNode params, String triggerType, String triggerReason,
                            boolean dryRun, boolean sideEffects, String actor) {
        this(definition, environmentId, conversationId, transcript, state, params, triggerType, triggerReason,
                dryRun, sideEffects, actor, null);
    }

    /** A copy carrying {@code system}. */
    public FunctionRunInput withSystem(JsonNode system) {
        return new FunctionRunInput(definition, environmentId, conversationId, transcript, state, params, triggerType,
                triggerReason, dryRun, sideEffects, actor, system);
    }
}
