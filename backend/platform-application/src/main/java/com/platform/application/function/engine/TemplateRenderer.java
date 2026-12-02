package com.platform.application.function.engine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code {{ expr }}} templates where every {@code expr} is JSONata.
 *
 * <ul>
 *   <li>A string that is exactly one {@code {{ expr }}} (surrounding whitespace ignored) keeps the
 *       expression's JSON type; undefined becomes JSON null.</li>
 *   <li>Otherwise every expression is stringified (strings as-is, objects/arrays as compact JSON,
 *       null/undefined as "") and concatenated with the literal text.</li>
 *   <li>Objects and arrays are walked recursively; keys are never templated.</li>
 * </ul>
 *
 * <p>The closing {@code }}} is found with a small scanner that skips string literals and nested
 * braces, so object constructors such as {@code {{ {'a': {'b': 1}} }}} work.
 */
public final class TemplateRenderer {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern IDENTIFIER = Pattern.compile("(?<![\\w$.'\"`])([A-Za-z_][A-Za-z0-9_]*)");

    private final JsonataEvaluator jsonata;

    public TemplateRenderer(JsonataEvaluator jsonata) {
        this.jsonata = jsonata;
    }

    /** Parses every string and compiles every expression; throws {@link FunctionExpressionException}. */
    public void compile(JsonNode templateValue) {
        walkStrings(templateValue, s -> {
            for (Segment seg : parse(s)) {
                if (seg.expression) {
                    jsonata.compile(seg.text);
                }
            }
        });
    }

    public JsonNode render(JsonNode templateValue, JsonNode context) {
        if (templateValue == null || templateValue.isMissingNode()) {
            return NullNode.getInstance();
        }
        Object input = JsonataEvaluator.toJava(context);
        return renderNode(templateValue, input);
    }

    /** Renders and coerces to a string (non-strings as compact JSON, null as ""). */
    public String renderString(JsonNode templateValue, JsonNode context) {
        return stringify(render(templateValue, context));
    }

    /** Top-level identifiers referenced by the template's expressions (e.g. {@code params}, {@code steps}). Best effort. */
    public static Set<String> referencedRoots(JsonNode templateValue) {
        Set<String> roots = new LinkedHashSet<>();
        for (String expr : expressions(templateValue)) {
            Matcher m = IDENTIFIER.matcher(stripStringLiterals(expr));
            while (m.find()) {
                roots.add(m.group(1));
            }
        }
        return roots;
    }

    /** The JSONata expression texts inside every {@code {{ }}} of the value; unterminated ones are skipped. */
    public static List<String> expressions(JsonNode templateValue) {
        List<String> out = new ArrayList<>();
        walkStrings(templateValue, s -> {
            try {
                for (Segment seg : parse(s)) {
                    if (seg.expression) {
                        out.add(seg.text);
                    }
                }
            } catch (FunctionExpressionException ignored) {
                // reported by compile()
            }
        });
        return out;
    }

    static String stringify(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return "";
        }
        if (value.isTextual()) {
            return value.textValue();
        }
        if (value.isValueNode()) {
            return value.asText();
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return value.toString();
        }
    }

    // ---------------------------------------------------------------- internals

    private JsonNode renderNode(JsonNode node, Object input) {
        if (node.isTextual()) {
            return renderText(node.textValue(), input);
        }
        if (node.isObject()) {
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                out.set(e.getKey(), renderNode(e.getValue(), input));
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = JsonNodeFactory.instance.arrayNode();
            for (JsonNode child : node) {
                out.add(renderNode(child, input));
            }
            return out;
        }
        return node.deepCopy();
    }

    private JsonNode renderText(String text, Object input) {
        if (!text.contains("{{")) {
            return JsonNodeFactory.instance.textNode(text);
        }
        List<Segment> segments = parse(text);
        List<Segment> nonBlank = segments.stream().filter(s -> s.expression || !s.text.isBlank()).toList();
        if (nonBlank.size() == 1 && nonBlank.get(0).expression) {
            return JsonataEvaluator.toNode(jsonata.evaluateRaw(nonBlank.get(0).text, input));
        }
        StringBuilder sb = new StringBuilder();
        for (Segment seg : segments) {
            if (seg.expression) {
                sb.append(stringify(JsonataEvaluator.toNode(jsonata.evaluateRaw(seg.text, input))));
            } else {
                sb.append(seg.text);
            }
        }
        return JsonNodeFactory.instance.textNode(sb.toString());
    }

    private record Segment(boolean expression, String text) {}

    private static List<Segment> parse(String s) {
        List<Segment> out = new ArrayList<>();
        int i = 0;
        StringBuilder literal = new StringBuilder();
        while (i < s.length()) {
            int open = s.indexOf("{{", i);
            if (open < 0) {
                literal.append(s, i, s.length());
                break;
            }
            literal.append(s, i, open);
            int close = findClose(s, open + 2);
            if (close < 0) {
                throw new FunctionExpressionException("unterminated '{{' in template");
            }
            String expr = s.substring(open + 2, close).trim();
            if (expr.isEmpty()) {
                throw new FunctionExpressionException("empty '{{ }}' in template");
            }
            if (!literal.isEmpty()) {
                out.add(new Segment(false, literal.toString()));
                literal.setLength(0);
            }
            out.add(new Segment(true, expr));
            i = close + 2;
        }
        if (!literal.isEmpty()) {
            out.add(new Segment(false, literal.toString()));
        }
        return out;
    }

    /** Index of the {@code }}} closing an expression starting at {@code from}, skipping strings and nested braces. */
    private static int findClose(String s, int from) {
        int depth = 0;
        char quote = 0;
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            switch (c) {
                case '"', '\'', '`' -> quote = c;
                case '{' -> depth++;
                case '}' -> {
                    if (depth == 0) {
                        if (i + 1 < s.length() && s.charAt(i + 1) == '}') {
                            return i;
                        }
                        return -1; // a lone '}' closing nothing
                    }
                    depth--;
                }
                default -> { }
            }
        }
        return -1;
    }

    private static String stripStringLiterals(String expr) {
        return expr.replaceAll("\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'", "\"\"");
    }

    private static void walkStrings(JsonNode node, Consumer<String> visitor) {
        if (node == null) {
            return;
        }
        if (node.isTextual()) {
            visitor.accept(node.textValue());
        } else if (node.isContainerNode()) {
            for (JsonNode child : node) {
                walkStrings(child, visitor);
            }
        }
    }
}
