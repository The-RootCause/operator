package com.platform.application.state;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Pure shape inference behind schema detection ({@link StateShapeObservationService}) — no I/O, so
 * every rule is unit-testable on its own.
 *
 * <p><b>Types</b> are JSON-schema names: {@code string}, {@code integer} (an integral number),
 * {@code number}, {@code boolean}, {@code object}, {@code array}, {@code null}. A union is the
 * canonical {@code |}-joined set in that order (e.g. {@code string|null}); {@code integer} folds into
 * {@code number} when both were seen. More than one member = "inconsistent".
 *
 * <p><b>Shape</b> (objects/arrays): {@code {"type": <union>, "seen": n, "properties": {field: shape},
 * "items": shape}}. Merging adds {@code seen} counts, unions types and merges properties/items
 * recursively, so a field's presence ratio is {@code field.seen / parent.seen}; {@code items.seen}
 * counts sampled array elements. Bounded work per value: depth ≤ {@value #MAX_DEPTH}, ≤
 * {@value #MAX_PROPERTIES} properties per object (extra ones are dropped and the node is marked
 * {@code "truncated": true}), the first {@value #MAX_ARRAY_ITEMS} items of an array.
 *
 * <p><b>Redaction</b>: a key whose lower-cased name contains {@code token}/{@code key}/
 * {@code secret}/{@code password}/{@code auth}/{@code email} never has example values kept; inside
 * an example, a nested field with such a name becomes {@code "[redacted]"}. Strings are truncated
 * to {@value #MAX_STRING_CHARS} chars, and an example whose JSON exceeds {@value #MAX_EXAMPLE_CHARS}
 * chars is kept as a truncated JSON string instead.
 */
public final class StateShapeInference {

    public static final int MAX_DEPTH = 5;
    public static final int MAX_PROPERTIES = 50;
    public static final int MAX_ARRAY_ITEMS = 20;
    public static final int MAX_EXAMPLES = 3;
    public static final int MAX_STRING_CHARS = 120;
    public static final int MAX_EXAMPLE_CHARS = 400;
    public static final String REDACTED = "[redacted]";

    private static final List<String> TYPE_ORDER =
            List.of("string", "integer", "number", "boolean", "object", "array", "null");
    private static final List<String> SECRET_MARKERS =
            List.of("token", "key", "secret", "password", "auth", "email");
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private StateShapeInference() {
    }

    /** The JSON-schema type name of one value ({@code null}/missing → {@code "null"}). */
    public static String typeOf(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return "null";
        }
        if (value.isTextual()) {
            return "string";
        }
        if (value.isIntegralNumber()) {
            return "integer";
        }
        if (value.isNumber()) {
            return "number";
        }
        if (value.isBoolean()) {
            return "boolean";
        }
        if (value.isObject()) {
            return "object";
        }
        if (value.isArray()) {
            return "array";
        }
        return "string"; // binary/POJO nodes never come out of a parsed request body
    }

    /** Canonical union of type names (each may itself be a {@code |}-union). Empty input → {@code ""}. */
    public static String union(Collection<String> types) {
        Set<String> members = new LinkedHashSet<>();
        for (String type : types) {
            if (type != null && !type.isBlank()) {
                members.addAll(Arrays.asList(type.split("\\|")));
            }
        }
        if (members.contains("integer") && members.contains("number")) {
            members.remove("integer");
        }
        return TYPE_ORDER.stream().filter(members::contains).collect(Collectors.joining("|"));
    }

    /** {@link #union} of a {@code {type: count}} map's keys. */
    public static String unionOfCounts(Map<String, Long> typeCounts) {
        return union(typeCounts.keySet());
    }

    public static boolean isInconsistent(String union) {
        return union != null && union.contains("|");
    }

    /** Whether a union includes a structured member (so a shape preview is meaningful). */
    public static boolean isStructured(String union) {
        return members(union).stream().anyMatch(t -> t.equals("object") || t.equals("array"));
    }

    /**
     * The declaration type ({@code STRING}/{@code NUMBER}/{@code BOOLEAN}/{@code OBJECT}/{@code ARRAY})
     * for an observed union, ignoring {@code null}; {@code null} when ambiguous (several non-null
     * members) or only {@code null} was ever seen.
     */
    public static String declarationType(String union) {
        List<String> nonNull = members(union).stream().filter(t -> !t.equals("null")).toList();
        if (nonNull.size() != 1) {
            return null;
        }
        return toDeclarationType(nonNull.get(0));
    }

    /**
     * Whether every non-null observed type fits {@code declaredType} (an {@code integer} fits
     * {@code NUMBER}; an unknown declared type matches anything, as in validation).
     */
    public static boolean matchesDeclared(String declaredType, String union) {
        if (declaredType == null) {
            return true;
        }
        String declared = declaredType.toUpperCase(Locale.ROOT);
        if (!List.of("STRING", "NUMBER", "BOOLEAN", "OBJECT", "ARRAY").contains(declared)) {
            return true;
        }
        return members(union).stream()
                .filter(t -> !t.equals("null"))
                .allMatch(t -> declared.equals(toDeclarationType(t)));
    }

    private static String toDeclarationType(String type) {
        return switch (type) {
            case "string" -> "STRING";
            case "integer", "number" -> "NUMBER";
            case "boolean" -> "BOOLEAN";
            case "object" -> "OBJECT";
            case "array" -> "ARRAY";
            default -> null;
        };
    }

    private static List<String> members(String union) {
        return union == null || union.isBlank() ? List.of() : Arrays.asList(union.split("\\|"));
    }

    /** The single-observation shape of {@code value} (see class javadoc), bounded in depth/width. */
    public static ObjectNode shapeOf(JsonNode value) {
        return shapeOf(value, 0);
    }

    private static ObjectNode shapeOf(JsonNode value, int depth) {
        ObjectNode shape = NODES.objectNode();
        shape.put("type", typeOf(value));
        shape.put("seen", 1);
        if (depth >= MAX_DEPTH || value == null) {
            return shape;
        }
        if (value.isObject()) {
            ObjectNode properties = NODES.objectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                if (properties.size() >= MAX_PROPERTIES) {
                    shape.put("truncated", true);
                    break;
                }
                properties.set(field.getKey(), shapeOf(field.getValue(), depth + 1));
            }
            shape.set("properties", properties);
        } else if (value.isArray()) {
            ObjectNode items = null;
            int sampled = 0;
            for (JsonNode item : value) {
                if (sampled++ >= MAX_ARRAY_ITEMS) {
                    break;
                }
                items = mergeShape(items, shapeOf(item, depth + 1));
            }
            if (items != null) {
                shape.set("items", items);
            }
        }
        return shape;
    }

    /** Merges two shapes (either may be {@code null}); never mutates its inputs. */
    public static ObjectNode mergeShape(ObjectNode a, ObjectNode b) {
        if (a == null) {
            return b == null ? null : b.deepCopy();
        }
        if (b == null) {
            return a.deepCopy();
        }
        ObjectNode merged = NODES.objectNode();
        merged.put("type", union(List.of(a.path("type").asText(""), b.path("type").asText(""))));
        merged.put("seen", a.path("seen").asLong(0) + b.path("seen").asLong(0));
        boolean truncated = a.path("truncated").asBoolean(false) || b.path("truncated").asBoolean(false);

        JsonNode aProps = a.get("properties");
        JsonNode bProps = b.get("properties");
        if (aProps != null || bProps != null) {
            ObjectNode properties = aProps instanceof ObjectNode existing ? existing.deepCopy() : NODES.objectNode();
            if (bProps != null) {
                Iterator<Map.Entry<String, JsonNode>> fields = bProps.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> field = fields.next();
                    JsonNode current = properties.get(field.getKey());
                    if (current == null && properties.size() >= MAX_PROPERTIES) {
                        truncated = true;
                        continue;
                    }
                    properties.set(field.getKey(), mergeShape(
                            current instanceof ObjectNode c ? c : null,
                            field.getValue() instanceof ObjectNode n ? n : null));
                }
            }
            merged.set("properties", properties);
        }
        JsonNode aItems = a.get("items");
        JsonNode bItems = b.get("items");
        if (aItems != null || bItems != null) {
            merged.set("items", mergeShape(aItems instanceof ObjectNode ai ? ai : null,
                    bItems instanceof ObjectNode bi ? bi : null));
        }
        if (truncated) {
            merged.put("truncated", true);
        }
        return merged;
    }

    /** Whether a key's name looks like it holds a credential or personal data (see class javadoc). */
    public static boolean looksSecret(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        return SECRET_MARKERS.stream().anyMatch(lower::contains);
    }

    /**
     * A storable example for {@code key}'s {@code value}: {@code null} (keep none) when the key
     * looks secret or the value is {@code null}; otherwise the value with nested secret-looking
     * fields redacted and long strings/large values truncated.
     */
    public static JsonNode exampleOf(String key, JsonNode value) {
        if (looksSecret(key) || value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        JsonNode redacted = redact(value, 0);
        String json = redacted.toString();
        if (json.length() > MAX_EXAMPLE_CHARS) {
            return TextNode.valueOf(json.substring(0, MAX_EXAMPLE_CHARS) + "…");
        }
        return redacted;
    }

    private static JsonNode redact(JsonNode value, int depth) {
        if (value.isTextual()) {
            String text = value.asText();
            return text.length() > MAX_STRING_CHARS ? TextNode.valueOf(text.substring(0, MAX_STRING_CHARS) + "…") : value;
        }
        if (depth >= MAX_DEPTH && value.isContainerNode()) {
            return TextNode.valueOf("…");
        }
        if (value.isObject()) {
            ObjectNode copy = NODES.objectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                copy.set(field.getKey(), looksSecret(field.getKey())
                        ? TextNode.valueOf(REDACTED)
                        : redact(field.getValue(), depth + 1));
            }
            return copy;
        }
        if (value.isArray()) {
            ArrayNode copy = NODES.arrayNode();
            int count = 0;
            for (JsonNode item : value) {
                if (count++ >= MAX_ARRAY_ITEMS) {
                    break;
                }
                copy.add(redact(item, depth + 1));
            }
            return copy;
        }
        return value;
    }
}
