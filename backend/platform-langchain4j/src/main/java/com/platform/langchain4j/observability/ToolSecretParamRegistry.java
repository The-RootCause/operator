package com.platform.langchain4j.observability;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared, in-memory {@code tool slug -> secret parameter names} map so {@link
 * ToolSpanDecorator} can redact a {@code SECRET}-sourced parameter's value out of
 * a tool-call trace span without threading the tool's (merged tool-level + grant-level) {@code
 * paramBindings} all the way down to the observability layer as a method parameter. Populated by
 * {@code com.platform.langchain4j.assembly.ToolSpecFactoryImpl.executorFor} — the one place that
 * already computes {@code ToolParamBindingResolver.merge(tool.paramBindings(), grantParamBindings)}
 * for wiring the actual {@code ParamBindingToolExecutor} — every time a tool's executor is built for
 * an assembly, keyed by {@link com.platform.domain.Tool#slug()} (the same string LangChain4j uses as
 * {@code ToolExecutionRequest#name()}, which is all {@link ToolSpanDecorator} has
 * to key off of).
 *
 * <p><b>Known limitation, deliberate given scope</b>: keyed by tool slug only, not by
 * conversation/invocation id — a tool slug is unique per environment, but this registry is a single
 * process-wide map, so two concurrent conversations against differently-configured same-slug tools
 * (e.g. two environments/deployments sharing a JVM) can transiently read each other's secret-param
 * set between one assembly's write and the next tool call's read. This only affects which parameter
 * *names* get redacted (always a superset-safe direction to err in — see {@link #register}), never
 * which values are resolved/sent, so the actual tool call behavior is unaffected either way; only
 * trace-span redaction fidelity has this narrow window. Documented in
 * {@code backend/platform-langchain4j/CLAUDE.md}'s "Per-grant parameter bindings" section rather than
 * fixed outright, since a proper fix (invocation-scoped keying) needs an id available before
 * {@code AiServiceStartedEvent} fires, which assembly time does not have.
 */
@Component
public class ToolSecretParamRegistry {

    private final Map<String, Set<String>> secretParamNamesByToolSlug = new ConcurrentHashMap<>();

    /** Records (overwriting any previous value) the current secret param names for {@code toolSlug}. */
    public void register(String toolSlug, Set<String> secretParamNames) {
        if (toolSlug == null) {
            return;
        }
        secretParamNamesByToolSlug.put(toolSlug, secretParamNames == null ? Set.of() : Set.copyOf(secretParamNames));
    }

    /** Never {@code null} — an empty set when {@code toolSlug} has no known secret-bound params. */
    public Set<String> secretParamNamesFor(String toolSlug) {
        return secretParamNamesByToolSlug.getOrDefault(toolSlug, Set.of());
    }
}
