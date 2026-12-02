package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * An agent's validated {@code runtime:} block (agent.yaml {@code runtime:}, {@code agents.runtime_options},
 * the API's {@code runtime} field). Every key is optional and every sub-object is nullable — an absent
 * key means "platform default", so an agent without a runtime block behaves exactly as before.
 *
 * <p>Keys today:
 * <ul>
 *   <li>{@code inheritSharedInstructions} / {@code inheritGuardrails} (boolean, default {@code true}):
 *       {@code false} drops the shared-instruction / guardrail layers inherited from agents above this
 *       one in the delegate/transfer chain (see {@code SystemPromptComposer}).</li>
 *   <li>{@code directTool} ({@link DirectToolOptions}): the agent makes exactly one scripted tool call
 *       and replies with a templated message — no LLM, no model config.</li>
 *   <li>{@code skills} ({@link AgentSkillOptions}): skills the agent can load on demand — library
 *       slugs and inline skills, optionally scoping their allowed tools (docs/skills.md).</li>
 *   <li>{@code guardrails} ({@link ReplyGuardrailOptions}): opt-in reply checks on the final reply
 *       (docs/reply-guardrails.md).</li>
 *   <li>{@code retrieval} ({@link RetrievalRuntimeOptions}): agent-level knowledge-base retrieval —
 *       contextual query rewrite, {@code minRelevance}/{@code weakHitThreshold} and an LLM re-ranker.</li>
 *   <li>{@code routing} ({@link RoutingRuntimeOptions}): hop-loop options — {@code hopCapFallbackMessage}.</li>
 * </ul>
 *
 * <p><b>Extension point.</b> Validation is a registry ({@link #SECTIONS}): one entry per top-level key,
 * holding its parser (JSON → typed value, throwing {@link RuntimeOptionsException} with a path) and its
 * canonical writer. Unknown keys are rejected with a 400 naming the key. Storage, YAML, the API, fork
 * snapshots and gitless merge all carry the canonical JSON ({@link #toJson()}) opaquely, so adding a key
 * (e.g. {@code retrieval}, {@code guardrails}, {@code skills}) is a change to this class only: a new
 * nullable record component, its {@code Section} entry, and an accessor default. Consumers then read the
 * typed component.
 */
public record AgentRuntimeOptions(
        Boolean inheritSharedInstructions,
        Boolean inheritGuardrails,
        DirectToolOptions directTool,
        AgentSkillOptions skills,
        ReplyGuardrailOptions guardrails,
        RetrievalRuntimeOptions retrieval,
        RoutingRuntimeOptions routing
) {

    private static final Logger log = LoggerFactory.getLogger(AgentRuntimeOptions.class);

    public static final AgentRuntimeOptions EMPTY = new AgentRuntimeOptions(null, null, null, null, null, null, null);

    /** One top-level key: how to parse it into a builder, and how to read it back for {@link #toJson()}. */
    private record Section(String key,
                           BiFunction<JsonNode, String, Object> parser,
                           Function<AgentRuntimeOptions, JsonNode> writer) {
    }

    private static final List<Section> SECTIONS = List.of(
            new Section("inheritSharedInstructions", AgentRuntimeOptions::parseBoolean,
                    o -> o.inheritSharedInstructions == null ? null : JsonNodeFactory.instance.booleanNode(o.inheritSharedInstructions)),
            new Section("inheritGuardrails", AgentRuntimeOptions::parseBoolean,
                    o -> o.inheritGuardrails == null ? null : JsonNodeFactory.instance.booleanNode(o.inheritGuardrails)),
            new Section("directTool", DirectToolOptions::parse,
                    o -> o.directTool == null ? null : o.directTool.toJson()),
            new Section("skills", AgentSkillOptions::parse,
                    o -> o.skills == null ? null : o.skills.toJson()),
            new Section("guardrails", ReplyGuardrailOptions::parse,
                    o -> o.guardrails == null ? null : o.guardrails.toJson()),
            new Section("retrieval", RetrievalRuntimeOptions::parse,
                    o -> o.retrieval == null ? null : o.retrieval.toJson()),
            new Section("routing", RoutingRuntimeOptions::parse,
                    o -> o.routing == null ? null : o.routing.toJson())
    );

    /** Known top-level keys, in canonical order. */
    public static List<String> knownKeys() {
        return SECTIONS.stream().map(Section::key).toList();
    }

    /**
     * Strict parse. {@code null}, JSON {@code null} and {@code {}} all give {@link #EMPTY}.
     *
     * @throws RuntimeOptionsException naming the offending path (unknown key, wrong type, ...)
     */
    public static AgentRuntimeOptions parse(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return EMPTY;
        }
        if (!node.isObject()) {
            throw new RuntimeOptionsException("", "runtime must be an object");
        }
        Map<String, Section> byKey = new LinkedHashMap<>();
        SECTIONS.forEach(s -> byKey.put(s.key(), s));
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        for (String name : names) {
            Section section = byKey.get(name);
            if (section == null) {
                throw new RuntimeOptionsException(name, "unknown runtime option '" + name + "' (known: "
                        + String.join(", ", byKey.keySet()) + ")");
            }
            JsonNode value = node.get(name);
            if (value == null || value.isNull()) {
                continue;
            }
            values.put(name, section.parser().apply(value, name));
        }
        return new AgentRuntimeOptions(
                (Boolean) values.get("inheritSharedInstructions"),
                (Boolean) values.get("inheritGuardrails"),
                (DirectToolOptions) values.get("directTool"),
                (AgentSkillOptions) values.get("skills"),
                emptyToNull((ReplyGuardrailOptions) values.get("guardrails")),
                (RetrievalRuntimeOptions) values.get("retrieval"),
                (RoutingRuntimeOptions) values.get("routing"));
    }

    /** {@link #parse} for a Java map (YAML), via Jackson's tree model. */
    public static AgentRuntimeOptions parseMap(Map<String, Object> raw) {
        return raw == null ? EMPTY : parse((JsonNode) Json.MAPPER.valueToTree(raw));
    }

    /** Parse for read paths: an invalid stored value logs and degrades to {@link #EMPTY}, never throws. */
    public static AgentRuntimeOptions lenient(JsonNode node) {
        try {
            return parse(node);
        } catch (RuntimeException e) {
            log.warn("Ignoring invalid stored runtime options: {}", e.getMessage());
            return EMPTY;
        }
    }

    /**
     * Validates {@code node} and returns its canonical JSON: key-sorted, nulls dropped, {@code null} when
     * empty (so "no options" is always stored as SQL NULL and never serialized into agent.yaml).
     */
    public static JsonNode canonicalize(JsonNode node) {
        return parse(node).toJson();
    }

    public boolean isEmpty() {
        return toJson() == null;
    }

    /** Canonical JSON (key-sorted, nulls dropped), {@code null} when no option is set. */
    public JsonNode toJson() {
        TreeMap<String, JsonNode> sorted = new TreeMap<>();
        for (Section section : SECTIONS) {
            JsonNode value = section.writer().apply(this);
            if (value != null && !value.isNull()) {
                sorted.put(section.key(), value);
            }
        }
        if (sorted.isEmpty()) {
            return null;
        }
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        sorted.forEach(out::set);
        return out;
    }

    /** Default {@code true}. */
    public boolean inheritsSharedInstructions() {
        return !Boolean.FALSE.equals(inheritSharedInstructions);
    }

    /** Default {@code true}. */
    public boolean inheritsGuardrails() {
        return !Boolean.FALSE.equals(inheritGuardrails);
    }

    /** {@code runtime.routing.hopCapFallbackMessage}, or {@code null}. */
    public String hopCapFallbackMessage() {
        return routing == null ? null : routing.hopCapFallbackMessage();
    }

    public boolean isDirectTool() {
        return directTool != null;
    }

    /** True when {@code runtime.skills} lists at least one skill. */
    public boolean hasSkills() {
        return skills != null && !skills.items().isEmpty();
    }

    /** True when {@code runtime.guardrails} enables at least one reply check (docs/reply-guardrails.md). */
    public boolean hasReplyGuardrails() {
        return guardrails != null && guardrails.hasChecks();
    }

    private static ReplyGuardrailOptions emptyToNull(ReplyGuardrailOptions options) {
        return options == null || !options.hasChecks() ? null : options;
    }

    private static Object parseBoolean(JsonNode value, String path) {
        if (!value.isBoolean()) {
            throw new RuntimeOptionsException(path, "must be true or false");
        }
        return value.booleanValue();
    }

    /** Shared Jackson mapper for tree conversions (no custom configuration needed). */
    static final class Json {
        static final ObjectMapper MAPPER = new ObjectMapper();

        private Json() {
        }
    }
}
