package com.platform.application.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.validation.InvalidFieldException;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import com.platform.langchain4j.runtime.RuntimeOptionsException;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Write-boundary handling of an agent's {@code runtime} value (API create/PUT): validation via
 * {@link AgentRuntimeOptions} with a 400 naming the exact field ({@code runtime.directTool.tool}, ...),
 * and the "absent keeps, {@code {}} clears" rule.
 */
public final class RuntimeOptionsInput {

    private RuntimeOptionsInput() {
    }

    /**
     * Canonical JSON for storage, or {@code null} for "no options" ({@code null}, JSON {@code null} or {@code {}}).
     *
     * @throws InvalidFieldException {@code field = "runtime" | "runtime.<path>"}
     */
    public static JsonNode canonicalOrThrow(JsonNode runtime) {
        try {
            return AgentRuntimeOptions.canonicalize(runtime);
        } catch (RuntimeOptionsException e) {
            throw new InvalidFieldException(e.path().isEmpty() ? "runtime" : "runtime." + e.path(), e.getMessage());
        }
    }

    /**
     * PUT semantics: {@code requested == null} (key absent) keeps {@code current}; JSON {@code null} or
     * {@code {}} clears; anything else is validated and replaces.
     */
    public static JsonNode resolveChange(JsonNode current, JsonNode requested) {
        if (requested == null || requested.isMissingNode()) {
            return current;
        }
        return canonicalOrThrow(requested);
    }

    /**
     * Where model config references live inside a runtime block: the reply-check verifier model
     * ({@code guardrails.grounding.modelConfigId}), the retrieval query-rewrite model
     * ({@code retrieval.queryTransform.modelConfig}) and the LLM re-ranker
     * ({@code retrieval.llmRerankModelConfigId}). Each is stored as an id and written to git as a slug.
     */
    public static final List<List<String>> MODEL_REF_PATHS = List.of(
            List.of("guardrails", "grounding", "modelConfigId"),
            List.of("retrieval", "queryTransform", "modelConfig"),
            List.of("retrieval", "llmRerankModelConfigId"));

    /**
     * {@code runtime} with every model reference at {@link #MODEL_REF_PATHS} replaced by
     * {@code mapper.apply(reference)} (a {@code null} result keeps the reference). Works on raw and
     * canonical blocks alike; the input is never mutated and is returned as is when nothing changes.
     */
    public static JsonNode mapModelRefs(JsonNode runtime, Function<String, String> mapper) {
        if (runtime == null || !runtime.isObject() || mapper == null) {
            return runtime;
        }
        JsonNode out = runtime;
        for (List<String> path : MODEL_REF_PATHS) {
            out = mapModelRefs(out, path, mapper);
        }
        return out;
    }

    /**
     * Resolves the model references of a runtime block (raw or canonical, see {@link #MODEL_REF_PATHS})
     * against the agent's project: each must name a chat-capable model config usable in {@code projectId}
     * — by id or by slug — (400 {@code field: runtime.<path>} otherwise) and is replaced by that config's
     * id. Run it before {@link #canonicalOrThrow} so a slug reaches the strict id parsers as an id.
     * {@code null} options or a null resolver pass through unchanged.
     */
    public static JsonNode resolveModelRefs(JsonNode runtime, UUID projectId, ModelConfigRefResolver resolver) {
        if (runtime == null || resolver == null) {
            return runtime;
        }
        JsonNode out = runtime;
        for (List<String> path : MODEL_REF_PATHS) {
            String field = "runtime." + String.join(".", path);
            out = mapModelRefs(out, path, reference -> resolver.resolveChatModel(reference, projectId)
                    .map(UUID::toString)
                    .orElseThrow(() -> new InvalidFieldException(field,
                            field + ": '" + reference + "' is not a chat model of this agent's project")));
        }
        return out;
    }

    private static JsonNode mapModelRefs(JsonNode runtime, List<String> onlyPath,
                                         Function<String, String> mapper) {
        if (runtime == null || !runtime.isObject()) {
            return runtime;
        }
        JsonNode parent = runtime;
        for (String key : onlyPath.subList(0, onlyPath.size() - 1)) {
            parent = parent.path(key);
        }
        String leaf = onlyPath.get(onlyPath.size() - 1);
        if (!parent.isObject() || !parent.path(leaf).isTextual()) {
            return runtime;
        }
        String reference = parent.get(leaf).asText();
        String mapped = mapper.apply(reference);
        if (mapped == null || mapped.equals(reference)) {
            return runtime;
        }
        JsonNode copy = runtime.deepCopy();
        JsonNode target = copy;
        for (String key : onlyPath.subList(0, onlyPath.size() - 1)) {
            target = target.path(key);
        }
        ((ObjectNode) target).put(leaf, mapped);
        return copy;
    }

    /** PUT semantics for the shared prompt texts: {@code null} keeps, blank clears, otherwise replaces. */
    public static String resolveText(String current, String requested) {
        if (requested == null) {
            return current;
        }
        return requested.isBlank() ? null : requested;
    }
}
