package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.Tool;
import com.platform.langchain4j.guard.ToolAccessContext;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * Turns a {@link Tool} row into the two things LangChain4j needs: a {@link ToolSpecification}
 * (what the model is told about the tool) and a {@link ToolExecutor} (how a call is actually
 * dispatched). {@link #executorFor} always returns an executor already wrapped by
 * {@code ToolAccessGuard} — callers never need to wrap it themselves.
 */
public interface ToolSpecFactory {

    /** Equivalent to {@link #specificationFor(Tool, JsonNode, JsonNode, JsonNode)} with a
     * {@code null} grant override and no {@code state}/{@code vars} to resolve
     * {@link Tool#triggerGuidance()} against (it will simply render any {@code {{...}}} syntax it
     * contains as empty/missing). Only the tool's own {@code paramBindings} are considered when
     * hiding non-{@code AGENT} parameters from the model. */
    ToolSpecification specificationFor(Tool tool);

    /**
     * Same as {@link #specificationFor(Tool)}, but also hides any parameter the given grant's own
     * {@code constraints.paramBindings} (may be {@code null}/empty) binds to a non-{@code AGENT}
     * source — even one the tool's own git-backed {@code paramBindings} leaves as {@code AGENT} (or
     * doesn't mention at all). The model must never be offered a fillable property for a parameter
     * it isn't allowed to supply, regardless of which layer (tool-level default or grant-level
     * override) is the one actually binding it.
     *
     * <p>{@code state}/{@code vars} resolve any {@code {{...}}} template syntax in
     * {@link Tool#triggerGuidance()} (folded into the returned specification's description) —
     * {@code state}/{@code vars} only, mirroring the same namespace restriction agent instructions
     * resolve under (a tool's own {@code input} schema doesn't exist yet at spec-build time). Either
     * may be {@code null} (resolves to missing/empty, never throws).
     */
    ToolSpecification specificationFor(Tool tool, JsonNode grantParamBindings, JsonNode state, JsonNode vars);

    /**
     * {@link #specificationFor(Tool, JsonNode, JsonNode, JsonNode)} with the per-message
     * {@code system.*} namespace available to {@code triggerGuidance} templates. Default ignores it.
     */
    default ToolSpecification specificationFor(
            Tool tool, JsonNode grantParamBindings, JsonNode state, JsonNode vars, JsonNode system) {
        return specificationFor(tool, grantParamBindings, state, vars);
    }

    ToolExecutor executorFor(Tool tool, ToolAccessContext accessContext);
}
