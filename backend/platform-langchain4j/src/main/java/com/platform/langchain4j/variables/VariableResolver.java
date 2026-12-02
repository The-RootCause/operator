package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.langchain4j.variables.TemplateAst.Namespace;
import com.platform.langchain4j.variables.TemplateAst.Node;
import com.platform.langchain4j.variables.TemplateAst.Path;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared {@code {{...}}} "advanced mustache" template engine for the three variable sources
 * ({@code input}/{@code state}/{@code vars}) — used by {@code HttpToolExecutor} to substitute into
 * {@code url}/header values/an optional {@code body} template, and (via {@link #render}) by
 * {@code AgentAssemblerImpl}/{@code ToolSpecFactoryImpl}/{@code DelegatingSubagentTool} to resolve
 * agent instructions, tool trigger guidance/grant description overrides, and subagent entry/exit
 * conditions. {@code JsSandboxToolExecutor} deliberately does <b>not</b> use this class: a
 * JavaScript tool gets {@code input}/{@code state}/{@code vars} injected as real JS objects/globals
 * (native {@code input.foo} access), so there is no string template to resolve there — only the
 * underlying data loading ({@link ToolVariablesPort}) is actually shared between the two executors.
 *
 * <p><b>Grammar</b> (single spec shared with the frontend TypeScript autocomplete parser):
 *
 * <pre>{@code
 * placeholder   := "{{" ws? path filter? ws? "}}"
 * section-open  := "{{#" ws? path ws? "}}"
 * section-inv   := "{{^" ws? path ws? "}}"
 * section-close := "{{/" ws? path ws? "}}"
 *
 * path          := namespace ("." segment)*
 *                | ("." | "this") ("." segment)*        // context-relative, only meaningful inside a section body
 * namespace     := "input" | "state" | "vars" | "system"
 * segment       := identifier "?"? index?
 * identifier    := [a-zA-Z_][a-zA-Z0-9_]*
 * index         := "[" digits "]" | "[]"
 * filter        := ws? "|" ws? "default" ws? ":" ws? literal
 * literal       := string-literal | number | "true" | "false" | "null"
 * }</pre>
 *
 * <p><b>Key design decisions</b> (see {@code lazy-hatching-liskov.md} plan for full rationale):
 * <ul>
 *   <li>Today's plain {@code {{ns.path}}} grammar is a strict subset of the above — no
 *       {@code []}/{@code ?}/{@code |}/{@code #}/{@code ^} tokens appear in any pre-existing
 *       template — so every previously-authored template renders identically unchanged.
 *   <li><b>Sections</b> ({@code {{#ns.path}}...{{/ns.path}}}, inverted {@code {{^...}}}) are the
 *       iteration/table mechanism: a truthy scalar renders the body once with the context
 *       unchanged; an array renders the body once per element with {@code .}/{@code this} inside
 *       the body resolving against that element; an object renders the body once with that object
 *       as the new context; falsy/missing/empty is skipped entirely. An inverted section is the
 *       exact complement — the native "render fallback text when missing" mechanism, e.g.
 *       {@code {{^state.bookings}}No bookings.{{/state.bookings}}}.
 *   <li><b>{@code bookings[0]}</b> (indexed) works anywhere as a path segment. Bare
 *       {@code bookings[]} is accepted syntax two ways only: as decorative sugar on a section
 *       opener ({@code {{#state.bookings[]}}} == {@code {{#state.bookings}}}), and inside a
 *       section body via {@code .}/{@code this} for the current-element reference (the real way to
 *       write a table cell is {@code {{#state.bookings}}{{.name}}{{/state.bookings}}}). A bare
 *       {@code {{state.bookings[].name}}} used as a plain placeholder <i>outside</i> any section is
 *       legal syntax but always renders as missing — no implicit join/concat guess.
 *   <li><b>{@code ?.} is a documented no-op.</b> Every path is already null-safe
 *       ({@link JsonNode#path}, never {@code #get}) — {@code booking.name} and
 *       {@code booking?.name} behave identically; the parser strips a {@code ?} immediately after
 *       an identifier and discards it.
 *   <li><b>Default fallback is {@code | default:<literal>}</b> (pipe-filter), not {@code ??} — see
 *       the plan for why {@code |} is the unambiguous mode-switch character for a linear,
 *       no-backtracking parser. v1 ships exactly one filter name ({@code default}), one literal
 *       argument (string/number/bool/null).
 *   <li><b>Nothing throws.</b> A syntax break (unclosed {@code {{}}, unknown filter, malformed
 *       index, mismatched section) fails open: the parser falls back to treating the offending
 *       {@code {} as literal text and keeps scanning, one character at a time if necessary. This is
 *       deliberate — a live HTTP call or agent turn must never break because of a typo mid-edit.
 *       {@link #validate(String)} exists separately to surface these as non-blocking save-time
 *       warnings.
 * </ul>
 *
 * <p><b>Live-verified</b> (this implementation predates that verification pass — landed correct on
 * first real testing, no changes needed): a {@code JAVASCRIPT} tool's {@code state.set("bookings",
 * [...])} followed by a real two-turn conversation confirmed both the section/array-iteration
 * mechanism itself ({@code {{#state.bookings}}- {{.name}}{{/state.bookings}}} correctly rendering
 * one line per element) and the documented once-per-turn resolution timing: turn 1's response
 * reflected the still-empty {@code {{^state.bookings}}} branch even though the same turn's tool
 * call populated {@code state.bookings} moments later (instructions had already been rendered
 * before that call), while turn 2 — a fresh render at turn-start — correctly saw the now-populated
 * array and read it back with zero further tool calls. Separately, a real {@code HTTP} tool
 * test-run with {@code {{vars.missingAmount | default:0}}}/{@code | default:false} in a JSON body
 * confirmed the receiving server actually got real JSON {@code 0}/{@code false} leaves, not the
 * strings {@code "0"}/{@code "false"}. The frontend's phase-aware autocomplete
 * ({@code variable-autocomplete.ts}'s {@code path}/{@code section-path}/{@code filter-name}/
 * {@code filter-arg} phases, the ARRAY-typed "as table" section-form suggestion, and the
 * {@code exitCondition}-only {@code input.task} suggestion) was independently confirmed live too,
 * via the real agent-instructions and subagent-condition editor fields.
 *
 * <p><b>Structure.</b> This class is the public entry point; the engine lives in package-private
 * collaborators: {@link TemplateParser} (grammar → {@link TemplateAst}), {@link TemplateRenderer}
 * (scope lookup, sections, defaults, formatting) and {@link TemplateValidator} (save-time
 * diagnostics).
 */
public final class VariableResolver {

    private VariableResolver() {
    }

    /** One save-time validation finding from {@link #validate(String)}. Never thrown, never blocks. */
    public record ValidationIssue(String message, int position) {
    }

    // ------------------------------------------------------------------------------------------
    // Public entry points — signatures unchanged from the pre-rewrite version, so HttpToolExecutor
    // and every other existing caller needs zero changes.
    // ------------------------------------------------------------------------------------------

    /**
     * Substitutes every {@code {{...}}} placeholder/section in {@code template} with its rendered
     * plain-text form (scalars via {@link JsonNode#asText()}; objects/arrays via
     * {@link JsonNode#toString()}; a missing/null value becomes an empty string, or the
     * {@code | default:} literal when present). Returns {@code template} unchanged if it contains
     * no template syntax; returns {@code null} if {@code template} is {@code null}. Never throws —
     * malformed syntax renders as literal text (see class javadoc).
     */
    public static String render(String template, JsonNode input, JsonNode state, JsonNode vars) {
        return render(template, input, state, vars, null);
    }

    /**
     * {@link #render(String, JsonNode, JsonNode, JsonNode)} plus the read-only {@code system}
     * namespace ({@code {{system.vf_now}}} etc. — computed fresh by the caller for this message /
     * tool call; see {@code SystemVariables} in this package). A {@code null} {@code system} makes
     * every {@code {{system.*}}} placeholder resolve as missing.
     */
    public static String render(String template, JsonNode input, JsonNode state, JsonNode vars, JsonNode system) {
        return TemplateRenderer.render(template, input, state, vars, system);
    }

    /**
     * Recursively renders a JSON template (typically an HTTP tool's {@code body} binding field):
     * object/array structure is preserved and every string leaf is processed as follows —
     * <ul>
     *   <li>a leaf whose entire (trimmed) text is exactly one placeholder (no surrounding text, no
     *       section) is replaced by the resolved value <i>as-is</i>, preserving its real JSON type
     *       (so {@code "{{input.count}}"} where {@code input.count} is a number becomes a JSON
     *       number, not the string {@code "3"}; a missing value with {@code | default:0} becomes a
     *       real JSON number {@code 0}, not the string {@code "0"});
     *   <li>any other string leaf (surrounding text, multiple placeholders, or a section) is run
     *       through {@link #render} and becomes a {@link TextNode}.
     * </ul>
     * Non-string, non-container nodes (numbers/booleans/null) pass through unchanged. Never throws.
     */
    public static JsonNode renderJson(JsonNode template, JsonNode input, JsonNode state, JsonNode vars) {
        return renderJson(template, input, state, vars, null);
    }

    /** {@link #renderJson(JsonNode, JsonNode, JsonNode, JsonNode)} plus the {@code system} namespace. */
    public static JsonNode renderJson(JsonNode template, JsonNode input, JsonNode state, JsonNode vars, JsonNode system) {
        return TemplateRenderer.renderJson(template, input, state, vars, system);
    }

    /**
     * Pure, side-effect-free save-time diagnostics: unclosed {@code {{}, unclosed/mismatched
     * sections, an unknown filter name, or a malformed {@code [...]} index. Returns an empty list
     * for a well-formed (or plain-text, template-free) string. Intended to be surfaced as a
     * non-blocking warning at save time — render-time behavior is unaffected either way (see class
     * javadoc: malformed syntax always fails open at render time, regardless of what this reports).
     */
    public static List<ValidationIssue> validate(String template) {
        return TemplateValidator.validate(template);
    }

    /**
     * Top-level {@code input} keys referenced anywhere in {@code template}: in a placeholder
     * ({@code {{input.city}}}, {@code {{input.order.id | default:""}}}), or a section opener/inverted
     * section ({@code {{#input.items}}}). Only the first path segment counts — {@code
     * {{input.order.id}}} consumes the {@code order} argument. Context-relative paths ({@code .name}
     * inside a section body) and the other namespaces are ignored. Used by {@code HttpToolExecutor}
     * to stop re-sending an argument as a query parameter once the URL/header template has already
     * consumed it. Never throws; {@code null}/template-free input returns an empty set.
     */
    public static Set<String> referencedInputKeys(String template) {
        Set<String> keys = new LinkedHashSet<>();
        if (template == null || !template.contains("{{")) {
            return keys;
        }
        collectInputKeys(new TemplateParser(template).parseTemplate(), keys);
        return keys;
    }

    private static void collectInputKeys(List<Node> nodes, Set<String> keys) {
        for (Node node : nodes) {
            if (node instanceof Node.Placeholder placeholder) {
                addInputKey(placeholder.path(), keys);
            } else if (node instanceof Node.Section section) {
                addInputKey(section.path(), keys);
                collectInputKeys(section.body(), keys);
            }
        }
    }

    private static void addInputKey(Path path, Set<String> keys) {
        if (path != null && path.namespace() == Namespace.INPUT && !path.segments().isEmpty()) {
            keys.add(path.segments().get(0).name());
        }
    }
}
