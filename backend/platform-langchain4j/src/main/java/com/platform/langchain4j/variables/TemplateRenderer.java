package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.langchain4j.variables.TemplateAst.Namespace;
import com.platform.langchain4j.variables.TemplateAst.Node;
import com.platform.langchain4j.variables.TemplateAst.Path;
import com.platform.langchain4j.variables.TemplateAst.Segment;

import java.util.List;

/**
 * Evaluates a parsed template against the {@code input}/{@code state}/{@code vars}/{@code system}
 * roots (and the section context): scope lookup, sections, {@code | default:} fallbacks, and the
 * plain-text / typed-JSON formatting of resolved values. Semantics are documented on
 * {@link VariableResolver}, the public entry point.
 */
final class TemplateRenderer {

    private TemplateRenderer() {
    }

    /** {@link VariableResolver#render(String, JsonNode, JsonNode, JsonNode, JsonNode)}. */
    static String render(String template, JsonNode input, JsonNode state, JsonNode vars, JsonNode system) {
        if (template == null) {
            return null;
        }
        List<Node> nodes = new TemplateParser(template).parseTemplate();
        StringBuilder out = new StringBuilder();
        renderNodes(nodes, input, state, vars, system, MissingNode.getInstance(), out);
        return out.toString();
    }

    /** {@link VariableResolver#renderJson(JsonNode, JsonNode, JsonNode, JsonNode, JsonNode)}. */
    static JsonNode renderJson(JsonNode template, JsonNode input, JsonNode state, JsonNode vars, JsonNode system) {
        if (template == null) {
            return JsonNodeFactory.instance.nullNode();
        }
        if (template.isNull() || template.isMissingNode()) {
            return template;
        }
        if (template.isTextual()) {
            return renderJsonText(template.asText(), input, state, vars, system);
        }
        if (template.isObject()) {
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            template.fields().forEachRemaining(entry ->
                    result.set(entry.getKey(), renderJson(entry.getValue(), input, state, vars, system)));
            return result;
        }
        if (template.isArray()) {
            ArrayNode result = JsonNodeFactory.instance.arrayNode();
            for (JsonNode element : template) {
                result.add(renderJson(element, input, state, vars, system));
            }
            return result;
        }
        return template;
    }

    private static void renderNodes(
            List<Node> nodes, JsonNode input, JsonNode state, JsonNode vars, JsonNode system, JsonNode context, StringBuilder out) {
        for (Node node : nodes) {
            if (node instanceof Node.Text text) {
                out.append(text.value());
            } else if (node instanceof Node.Placeholder placeholder) {
                out.append(renderPlaceholderText(placeholder, input, state, vars, system, context));
            } else if (node instanceof Node.Section section) {
                renderSection(section, input, state, vars, system, context, out);
            }
        }
    }

    private static void renderSection(
            Node.Section section, JsonNode input, JsonNode state, JsonNode vars, JsonNode system, JsonNode context, StringBuilder out) {
        JsonNode value = resolvePath(rootFor(section.path().namespace(), input, state, vars, system, context), section.path().segments());
        boolean truthy = isTruthy(value);
        if (section.inverted()) {
            if (!truthy) {
                renderNodes(section.body(), input, state, vars, system, context, out);
            }
            return;
        }
        if (!truthy) {
            return;
        }
        if (value.isArray()) {
            for (JsonNode element : value) {
                renderNodes(section.body(), input, state, vars, system, element, out);
            }
        } else if (value.isObject()) {
            renderNodes(section.body(), input, state, vars, system, value, out);
        } else {
            // Truthy scalar: body renders once, context unchanged.
            renderNodes(section.body(), input, state, vars, system, context, out);
        }
    }

    private static String renderPlaceholderText(
            Node.Placeholder placeholder, JsonNode input, JsonNode state, JsonNode vars, JsonNode system, JsonNode context) {
        JsonNode value = resolvePlaceholderValue(placeholder.path(), input, state, vars, system, context);
        if (isMissingOrNull(value)) {
            return placeholder.filter() != null ? literalAsPlainText(placeholder.filter().literal()) : "";
        }
        return asPlainText(value);
    }

    private static JsonNode resolvePlaceholderValue(
            Path path, JsonNode input, JsonNode state, JsonNode vars, JsonNode system, JsonNode context) {
        if (hasProjectionSegment(path)) {
            // Bare unindexed projection (bookings[].x) used as a plain placeholder outside a
            // section is legal syntax but always renders as missing — no implicit join/concat.
            return MissingNode.getInstance();
        }
        return resolvePath(rootFor(path.namespace(), input, state, vars, system, context), path.segments());
    }

    private static JsonNode renderJsonText(String text, JsonNode input, JsonNode state, JsonNode vars, JsonNode system) {
        List<Node> nodes = new TemplateParser(text.trim()).parseTemplate();
        if (nodes.size() == 1 && nodes.get(0) instanceof Node.Placeholder placeholder) {
            JsonNode value = resolvePlaceholderValue(placeholder.path(), input, state, vars, system, MissingNode.getInstance());
            if (isMissingOrNull(value)) {
                return placeholder.filter() != null ? placeholder.filter().literal() : NullNode.getInstance();
            }
            return value;
        }
        return TextNode.valueOf(render(text, input, state, vars, system));
    }

    private static boolean hasProjectionSegment(Path path) {
        for (Segment segment : path.segments()) {
            if (segment.projection()) {
                return true;
            }
        }
        return false;
    }

    private static JsonNode rootFor(Namespace namespace, JsonNode input, JsonNode state, JsonNode vars, JsonNode system, JsonNode context) {
        JsonNode root = switch (namespace) {
            case INPUT -> input;
            case STATE -> state;
            case VARS -> vars;
            case SYSTEM -> system;
            case CONTEXT -> context;
        };
        return root == null ? MissingNode.getInstance() : root;
    }

    private static JsonNode resolvePath(JsonNode root, List<Segment> segments) {
        JsonNode current = root == null ? MissingNode.getInstance() : root;
        for (Segment segment : segments) {
            current = current.path(segment.name());
            if (segment.index().isPresent()) {
                // JsonNode#path(int) is null-safe for both an out-of-bounds array index and
                // indexing into a non-array node — both fall through to MissingNode with no
                // special-casing needed.
                current = current.path(segment.index().getAsInt());
            }
            // A bare "[]" projection segment is a no-op for resolution purposes (decorative sugar
            // on a section opener, or — outside a section — short-circuited to missing above).
        }
        return current;
    }

    private static boolean isMissingOrNull(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull();
    }

    private static String asPlainText(JsonNode node) {
        if (isMissingOrNull(node)) {
            return "";
        }
        return node.isTextual() ? node.asText() : node.toString();
    }

    private static String literalAsPlainText(JsonNode literal) {
        if (literal == null || literal.isNull()) {
            return "";
        }
        return literal.isTextual() ? literal.asText() : literal.toString();
    }

    /**
     * Mustache-style truthiness: {@code false}, empty string, empty array, numeric {@code 0}, and
     * missing/null are all falsy; a present object (even {@code {}}) and every other value are
     * truthy. Not explicitly pinned by the plan's semantics table for the numeric/empty-string
     * cases — chosen for consistency with JS-flavored truthiness (this codebase's other
     * variable-adjacent scripting surface is the JAVASCRIPT tool kind) and locked in by
     * {@code VariableResolverTest}.
     */
    private static boolean isTruthy(JsonNode value) {
        if (isMissingOrNull(value)) {
            return false;
        }
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isTextual()) {
            return !value.asText().isEmpty();
        }
        if (value.isArray()) {
            return !value.isEmpty();
        }
        if (value.isNumber()) {
            return value.asDouble() != 0.0;
        }
        return true;
    }
}
