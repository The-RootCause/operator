package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * {@code runtime.directTool}: the agent is a scripted, zero-token "model" ({@code DirectToolChatModel})
 * that makes exactly one call to {@code tool} with {@code arguments} (every string leaf is a
 * {@code {{...}}} template over {@code input}/{@code state}/{@code vars}), then replies with
 * {@code message}.
 *
 * <pre>
 * directTool:
 *   tool: request_human_handoff          # the tool name as exposed to the agent (a granted tool's slug or a built-in)
 *   arguments:
 *     reason: "{{input.reason}}"
 *     summary: "{{input.message}}"
 *   message: "A colleague will take over shortly."   # or a switch:
 *   # message:
 *   #   select: "{{state.language}}"
 *   #   cases: {de: "...", fr: "..."}
 *   #   default: "..."
 * </pre>
 */
public record DirectToolOptions(String tool, JsonNode arguments, MessageTemplate message) {

    private static final Pattern TOOL_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final Set<String> KEYS = Set.of("tool", "arguments", "message");

    static Object parse(JsonNode node, String path) {
        if (!node.isObject()) {
            throw new RuntimeOptionsException(path, "must be an object with tool, arguments and message");
        }
        rejectUnknown(node, KEYS, path);
        JsonNode tool = node.get("tool");
        if (tool == null || !tool.isTextual() || tool.asText().isBlank()) {
            throw new RuntimeOptionsException(path + ".tool", "is required (the tool name to call)");
        }
        if (!TOOL_NAME.matcher(tool.asText().trim()).matches()) {
            throw new RuntimeOptionsException(path + ".tool",
                    "must be a tool name (letters, digits, '_' or '-', at most 64 characters)");
        }
        JsonNode arguments = node.get("arguments");
        if (arguments != null && !arguments.isNull() && !arguments.isObject()) {
            throw new RuntimeOptionsException(path + ".arguments", "must be an object of argument name to value/template");
        }
        JsonNode message = node.get("message");
        if (message == null || message.isNull()) {
            throw new RuntimeOptionsException(path + ".message", "is required (the reply after the tool call)");
        }
        return new DirectToolOptions(tool.asText().trim(),
                arguments == null || arguments.isNull() ? JsonNodeFactory.instance.objectNode() : sortKeys(arguments),
                MessageTemplate.parse(message, path + ".message"));
    }

    JsonNode toJson() {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        if (arguments != null && !arguments.isEmpty()) {
            out.set("arguments", sortKeys(arguments));
        }
        out.set("message", message.toJson());
        out.put("tool", tool);
        return out;
    }

    static void rejectUnknown(JsonNode node, Set<String> allowed, String path) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        for (String name : names) {
            if (!allowed.contains(name)) {
                throw new RuntimeOptionsException(path + "." + name, "unknown key '" + name + "' (allowed: "
                        + String.join(", ", new TreeSet<>(allowed)) + ")");
            }
        }
    }

    static JsonNode sortKeys(JsonNode node) {
        if (node.isObject()) {
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            node.fields().forEachRemaining(e -> sorted.put(e.getKey(), sortKeys(e.getValue())));
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            sorted.forEach(out::set);
            return out;
        }
        if (node.isArray()) {
            var out = JsonNodeFactory.instance.arrayNode();
            node.forEach(child -> out.add(sortKeys(child)));
            return out;
        }
        return node;
    }

    /**
     * The reply: either one template ({@code text}) or a switch — {@code select} is rendered, trimmed and
     * looked up in {@code cases}; no match uses {@code defaultText}.
     */
    public record MessageTemplate(String text, String select, Map<String, String> cases, String defaultText) {

        private static final Set<String> SWITCH_KEYS = Set.of("select", "cases", "default");

        public static MessageTemplate of(String text) {
            return new MessageTemplate(text, null, null, null);
        }

        public boolean isSwitch() {
            return select != null;
        }

        static MessageTemplate parse(JsonNode node, String path) {
            if (node.isTextual()) {
                if (node.asText().isBlank()) {
                    throw new RuntimeOptionsException(path, "must not be blank");
                }
                return of(node.asText());
            }
            if (!node.isObject()) {
                throw new RuntimeOptionsException(path, "must be a text template or {select, cases, default}");
            }
            rejectUnknown(node, SWITCH_KEYS, path);
            JsonNode select = node.get("select");
            if (select == null || !select.isTextual() || select.asText().isBlank()) {
                throw new RuntimeOptionsException(path + ".select", "is required (a template whose value picks a case)");
            }
            JsonNode cases = node.get("cases");
            if (cases == null || !cases.isObject() || cases.isEmpty()) {
                throw new RuntimeOptionsException(path + ".cases", "must be a non-empty object of case value to text");
            }
            Map<String, String> parsedCases = new LinkedHashMap<>();
            List<String> keys = new ArrayList<>();
            cases.fieldNames().forEachRemaining(keys::add);
            for (String key : keys) {
                JsonNode value = cases.get(key);
                if (key.isBlank()) {
                    throw new RuntimeOptionsException(path + ".cases", "case values must not be blank");
                }
                if (value == null || !value.isTextual() || value.asText().isBlank()) {
                    throw new RuntimeOptionsException(path + ".cases." + key, "must be a non-blank text template");
                }
                parsedCases.put(key, value.asText());
            }
            JsonNode defaultText = node.get("default");
            if (defaultText == null || !defaultText.isTextual() || defaultText.asText().isBlank()) {
                throw new RuntimeOptionsException(path + ".default", "is required (used when no case matches)");
            }
            return new MessageTemplate(null, select.asText(), new TreeMap<>(parsedCases), defaultText.asText());
        }

        JsonNode toJson() {
            if (!isSwitch()) {
                return JsonNodeFactory.instance.textNode(text);
            }
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            ObjectNode casesNode = out.putObject("cases");
            new TreeMap<>(cases).forEach(casesNode::put);
            out.put("default", defaultText);
            out.put("select", select);
            return out;
        }

        /**
         * Picks the template to render: {@code text}, or the case matching {@code renderedSelect}
         * (trimmed; exact match first, then case-insensitive), else {@code defaultText}.
         */
        public String pick(String renderedSelect) {
            if (!isSwitch()) {
                return text;
            }
            String key = renderedSelect == null ? "" : renderedSelect.trim();
            if (cases.containsKey(key)) {
                return cases.get(key);
            }
            for (Map.Entry<String, String> entry : cases.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(key)) {
                    return entry.getValue();
                }
            }
            return defaultText;
        }
    }
}
