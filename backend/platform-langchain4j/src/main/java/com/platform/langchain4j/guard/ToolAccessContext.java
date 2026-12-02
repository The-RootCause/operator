package com.platform.langchain4j.guard;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The set of tool ids granted to an agent for the current assembly, used by {@link ToolAccessGuard}
 * to re-check access at call time. Also carries {@code conversationId} — {@code null} for a
 * standalone/test-run assembly with no conversation to attach state to — so
 * {@code ToolSpecFactoryImpl} can build an {@code HttpToolExecutor}/{@code JsSandboxToolExecutor}
 * that resolves/persists the {@code state} variable namespace against the right
 * {@code conversation_state} rows without threading a separate parameter through every layer.
 *
 * <p>{@code paramBindingsByToolId} (one grant's {@code constraints.paramBindings} per granted tool
 * id, never containing a value for a tool whose grant has no bindings set) and {@code
 * callerInputs} (this turn's {@code ExecutionContext#callerInputs()}, carried down here so {@code
 * ToolSpecFactoryImpl.executorFor} can build a {@code ParamBindingToolExecutor} without a separate
 * parameter) exist for the same reason: a {@code source: "caller"}/{@code "state"}/{@code "global"}
 * param binding needs to be resolved at the point a tool's {@code ToolExecutor} is actually built,
 * not threaded through as yet another method parameter. Both default to an empty map for every
 * existing caller that doesn't yet have bindings to pass.
 */
public record ToolAccessContext(
        UUID agentId,
        Set<UUID> grantedToolIds,
        UUID conversationId,
        Map<UUID, JsonNode> paramBindingsByToolId,
        Map<String, JsonNode> callerInputs) {

    /** Convenience constructor for callers with no conversation in scope (e.g. delegation setup
     * paths that don't themselves build tool executors). */
    public ToolAccessContext(UUID agentId, Set<UUID> grantedToolIds) {
        this(agentId, grantedToolIds, null, Map.of(), Map.of());
    }
}
