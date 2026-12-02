package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.langchain4j.variables.ToolParamBindingResolver;
import com.platform.langchain4j.variables.ToolVariablesPort;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.service.tool.ToolExecutor;

import java.util.Map;
import java.util.UUID;

/**
 * Wraps a tool's own {@link ToolExecutor} so that the already-merged (tool-level default + grant
 * override, grant winning per parameter name — see {@link ToolParamBindingResolver#merge}) {@code
 * paramBindings} override whatever value the model itself generated for that argument, before the
 * inner executor ever sees the request. Sits between {@code ToolAccessGuard} and the tool-kind-
 * specific delegate in the executor chain {@code ToolSpecFactoryImpl.executorFor} builds — i.e.
 * call order for a bound tool is {@code ToolAccessGuard.wrap(...)} → this class → {@code
 * HttpToolExecutor}/{@code JsSandboxToolExecutor}/etc.
 *
 * <p>Resolution itself is delegated entirely to {@link ToolParamBindingResolver#rewriteArguments}
 * (this class used to inline the per-source switch itself — see git history — before that shared
 * resolver existed); {@code ToolSpecFactoryImpl.executorFor} is the one call site responsible for
 * merging a tool's own {@code paramBindings} with the current grant's {@code
 * constraints.paramBindings} before constructing this class, so by the time an instance exists here
 * there is exactly one binding layer left to apply, not two to reconcile.
 *
 * <p>Binding resolution is "override when available, not blank out otherwise": a
 * {@code STATE}/{@code GLOBAL}/{@code SECRET}/{@code CALLER} binding whose resolved value is
 * null/missing leaves the LLM's own argument (or its absence) untouched rather than clearing it —
 * except {@code STATE}, which has its own {@code fallback} literal as a middle tier before that.
 * {@code AGENT} (or any unrecognized/missing {@code source}, or a binding missing its lookup key
 * field) is a no-op — the LLM's value always wins for that parameter. {@code source} is matched
 * case-insensitively, but the canonical wire values are uppercase
 * ({@code "AGENT"}/{@code "STATE"}/{@code "GLOBAL"}/{@code "SECRET"}/{@code "CALLER"}).
 */
public final class ParamBindingToolExecutor implements ToolExecutor {

    private final ToolExecutor delegate;
    private final JsonNode paramBindings;
    private final ToolVariablesPort toolVariablesPort;
    private final UUID environmentId;
    private final UUID conversationId;
    private final Map<String, JsonNode> callerInputs;
    private final ObjectMapper objectMapper;

    public ParamBindingToolExecutor(
            ToolExecutor delegate,
            JsonNode paramBindings,
            ToolVariablesPort toolVariablesPort,
            UUID environmentId,
            UUID conversationId,
            Map<String, JsonNode> callerInputs,
            ObjectMapper objectMapper) {
        this.delegate = delegate;
        this.paramBindings = paramBindings;
        this.toolVariablesPort = toolVariablesPort;
        this.environmentId = environmentId;
        this.conversationId = conversationId;
        this.callerInputs = callerInputs == null ? Map.of() : callerInputs;
        this.objectMapper = objectMapper;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        ObjectNode args = parseArguments(request.arguments());
        ObjectNode rewritten = ToolParamBindingResolver.rewriteArguments(
                paramBindings, args, toolVariablesPort, environmentId, conversationId, callerInputs);
        ToolExecutionRequest rebuilt = request.toBuilder().arguments(rewritten.toString()).build();
        return delegate.execute(rebuilt, memoryId);
    }

    private ObjectNode parseArguments(String rawArguments) {
        if (rawArguments == null || rawArguments.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode parsed = objectMapper.readTree(rawArguments);
            return parsed.isObject() ? (ObjectNode) parsed : objectMapper.createObjectNode();
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }
}
