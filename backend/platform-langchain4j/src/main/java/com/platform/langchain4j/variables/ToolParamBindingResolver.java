package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Shared engine for the parameter-binding system: merges a tool's own git-backed default {@code
 * paramBindings} (see {@code Tool.paramBindings}'s javadoc) with a grant's {@code
 * agent_tool_grants.constraints.paramBindings} override (see {@code platform-langchain4j/CLAUDE.md}'s
 * "Per-grant parameter bindings" section), and exposes the introspection/resolution primitives both
 * {@link com.platform.langchain4j.assembly.ToolSpecFactoryImpl} (schema hiding) and {@code
 * ParamBindingToolExecutor}/{@code ToolTestRunService} (argument rewriting) need. Styled like {@link
 * VariableResolver} in this same package: final class, private constructor, static methods only.
 *
 * <p>Both the tool-level and grant-level {@code paramBindings} shapes are, as of this writing,
 * byte-for-byte identical JSON objects keyed by parameter name — each value shaped
 * {@code {"source": "AGENT"|"STATE"|"GLOBAL"|"SECRET"|"CALLER"|"SYSTEM", "stateKey"|"varKey"|"key": "...",
 * "fallback": <literal>}} — except {@code CALLER} only makes sense (and is only ever set) at the
 * grant layer, since it resolves against {@code ExecutionContext.callerInputs()}, a per-invocation
 * concept a tool's own git-backed definition has no business referencing. {@code source} is matched
 * case-insensitively everywhere in this class; missing/blank/unrecognized is treated as {@code
 * AGENT} (no-op — the LLM's own argument wins). {@code SYSTEM} ({@code {"source": "SYSTEM", "key":
 * "vf_now", "fallback"?}}) binds a read-only {@code system.*} variable, computed fresh per call.
 */
public final class ToolParamBindingResolver {

    private ToolParamBindingResolver() {
    }

    /**
     * Merges a tool's own default bindings with a grant's override bindings, per parameter name —
     * the grant wins whenever both set the same parameter name; a parameter set at only one layer
     * passes through unchanged. Either argument may be {@code null}/non-object/empty. Always
     * returns a fresh {@link ObjectNode} (never {@code null}, empty when both inputs are empty).
     */
    public static ObjectNode merge(JsonNode toolDefaultBindings, JsonNode grantOverrideBindings) {
        ObjectNode merged = JsonNodeFactory.instance.objectNode();
        copyInto(merged, toolDefaultBindings);
        copyInto(merged, grantOverrideBindings);
        return merged;
    }

    private static void copyInto(ObjectNode target, JsonNode source) {
        if (source != null && source.isObject()) {
            source.fields().forEachRemaining(entry -> target.set(entry.getKey(), entry.getValue()));
        }
    }

    /**
     * Names of every parameter whose declared {@code source} is anything other than {@code AGENT}
     * (missing/blank/{@code "agent"}, case-insensitive, all count as {@code AGENT}). These are the
     * parameters that must be hidden from the LLM-facing {@code JsonObjectSchema} — see {@code
     * ToolSpecFactoryImpl.specificationFor}/{@code AgentAssemblerImpl.addGrantedTools}.
     */
    public static Set<String> nonAgentParamNames(JsonNode paramBindings) {
        return paramNamesWhere(paramBindings, source -> !"AGENT".equals(source));
    }

    /**
     * Names of every parameter whose declared {@code source} is {@code SECRET} — used to redact a
     * resolved value from a trace span/log/tool-run response rather than ever surfacing it in
     * plaintext outside the actual outbound call. Mechanically {@code SECRET} resolves identically
     * to {@code GLOBAL} (same {@code varKey} lookup against {@code
     * ToolVariablesPort.loadEnvironmentVariables}, which already returns secrets decrypted) — this
     * is purely a semantic label distinguishing which resolved values need redaction.
     */
    public static Set<String> secretParamNames(JsonNode paramBindings) {
        return paramNamesWhere(paramBindings, "SECRET"::equals);
    }

    private static Set<String> paramNamesWhere(JsonNode paramBindings, Predicate<String> predicate) {
        if (paramBindings == null || !paramBindings.isObject()) {
            return Set.of();
        }
        Set<String> names = new LinkedHashSet<>();
        Iterator<Map.Entry<String, JsonNode>> fields = paramBindings.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            if (predicate.test(sourceOf(entry.getValue()))) {
                names.add(entry.getKey());
            }
        }
        return names;
    }

    private static String sourceOf(JsonNode binding) {
        if (binding == null || !binding.isObject()) {
            return "AGENT";
        }
        String source = binding.path("source").asText("AGENT");
        return source == null || source.isBlank() ? "AGENT" : source.toUpperCase(Locale.ROOT);
    }

    /**
     * Rewrites {@code args} in place (and returns it) so that every non-{@code AGENT}-sourced
     * parameter in {@code paramBindings} carries its resolved value instead of whatever the LLM
     * itself supplied (or its absence) — "override when available, not blank out otherwise": a
     * resolution miss (no such state/global key set and, for {@code STATE}, no {@code fallback}
     * either, or a {@code CALLER} bucket that doesn't apply to this call) leaves {@code args}
     * untouched for that parameter. This is the same resolution logic {@code
     * ParamBindingToolExecutor} used to inline before this class existed (see its own javadoc's
     * now-resolved TODO) — extracted here so {@code ToolTestRunService} can apply the exact same
     * tool-level-only resolution to a draft, never-persisted tool's test-run call, which has no
     * {@code tool.id()}/grant to go through {@code ToolSpecFactoryImpl.executorFor} for.
     */
    public static ObjectNode rewriteArguments(
            JsonNode paramBindings,
            ObjectNode args,
            ToolVariablesPort variablesPort,
            UUID environmentId,
            UUID conversationId,
            Map<String, JsonNode> callerInputs) {
        if (paramBindings == null || !paramBindings.isObject() || paramBindings.size() == 0) {
            return args;
        }
        Map<String, JsonNode> inputs = callerInputs == null ? Map.of() : callerInputs;

        // Lazily loaded, at most once each, and only if a binding actually needs them.
        JsonNode conversationState = null;
        JsonNode environmentVariables = null;
        JsonNode systemVariables = null;

        Iterator<Map.Entry<String, JsonNode>> fields = paramBindings.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String paramName = entry.getKey();
            JsonNode binding = entry.getValue();
            if (binding == null || !binding.isObject()) {
                continue;
            }
            String source = sourceOf(binding);

            JsonNode resolved;
            switch (source) {
                case "STATE" -> {
                    String stateKey = binding.hasNonNull("stateKey") ? binding.get("stateKey").asText() : null;
                    if (stateKey == null) {
                        continue;
                    }
                    if (conversationState == null) {
                        conversationState = variablesPort.loadConversationState(conversationId);
                    }
                    JsonNode fromState = conversationState.get(stateKey);
                    // Three-tier: bound state value -> binding's own literal fallback -> LLM's own value.
                    resolved = isPresent(fromState) ? fromState : binding.get("fallback");
                }
                case "GLOBAL", "SECRET" -> {
                    String varKey = binding.hasNonNull("varKey") ? binding.get("varKey").asText() : null;
                    if (varKey == null) {
                        continue;
                    }
                    if (environmentVariables == null) {
                        environmentVariables = variablesPort.loadEnvironmentVariables(environmentId);
                    }
                    resolved = environmentVariables.get(varKey);
                }
                case "CALLER" -> {
                    // Grant-override-layer-only in practice (no tool-level UI sets this), but resolved
                    // generically here all the same — it's just a lookup against whatever bucket the
                    // caller passed in.
                    String key = binding.hasNonNull("key") ? binding.get("key").asText() : null;
                    resolved = key == null ? null : inputs.get(key);
                }
                case "SYSTEM" -> {
                    // Read-only computed namespace (system.vf_now, system.turn, ...), loaded fresh for
                    // this call — see ToolVariablesPort#loadSystemVariables.
                    String key = binding.hasNonNull("key") ? binding.get("key").asText() : null;
                    if (key == null) {
                        continue;
                    }
                    if (systemVariables == null) {
                        systemVariables = variablesPort.loadSystemVariables(conversationId, environmentId);
                    }
                    JsonNode fromSystem = systemVariables == null ? null : systemVariables.get(key);
                    resolved = isPresent(fromSystem) ? fromSystem : binding.get("fallback");
                }
                default -> resolved = null; // AGENT or unrecognized: LLM's own value always wins.
            }

            if (isPresent(resolved)) {
                args.set(paramName, resolved);
            }
        }
        return args;
    }

    private static boolean isPresent(JsonNode node) {
        return node != null && !node.isNull() && !node.isMissingNode();
    }
}
