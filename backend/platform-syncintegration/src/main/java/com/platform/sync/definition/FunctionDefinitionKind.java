package com.platform.sync.definition;

import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedFunction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.platform.sync.definition.DefinitionMaps.requireId;
import static com.platform.sync.definition.DefinitionMaps.sortKeysDeep;

/** {@code functions/<slug>/function.yaml} (docs/functions.md). */
public final class FunctionDefinitionKind implements DefinitionKind {

    /** Fixed top-level order for function.yaml; steps keep their order, nested maps are key-sorted. */
    private static final List<String> KEY_ORDER = List.of("slug", "name", "description", "params", "triggers", "startStepId", "steps");

    @Override
    public String key() {
        return "function";
    }

    @Override
    public String snapshotType() {
        return "FUNCTION";
    }

    @Override
    public String directory() {
        return "functions";
    }

    @Override
    public String fileName() {
        return "function.yaml";
    }

    @Override
    public String label() {
        return "Function";
    }

    @Override
    public String pluralLabel() {
        return "Functions";
    }

    @Override
    public Class<? extends ParsedEntity> parsedType() {
        return ParsedFunction.class;
    }

    @Override
    public List<String> refFields() {
        return List.of("steps[].modelConfig", "steps[].tool");
    }

    @Override
    public ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha) {
        String id = requireId(raw, filePath);
        String slug = slugOf(filePath);
        @SuppressWarnings("unchecked")
        Map<String, Object> definition = (Map<String, Object>) yaml11BooleanKeys(raw);
        definition.remove("id");
        definition.put("slug", slug);
        return new ParsedFunction(id, filePath, blobSha, slug, definition);
    }

    @Override
    public Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        ParsedFunction f = (ParsedFunction) entity;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.id());
        Map<String, Object> def = f.definition() == null ? Map.of() : f.definition();
        for (String key : KEY_ORDER) {
            if (def.get(key) != null) {
                m.put(key, sortKeysDeep(def.get(key)));
            }
        }
        new TreeMap<>(def).forEach((k, v) -> {
            if (!"id".equals(k) && !KEY_ORDER.contains(k) && v != null) {
                m.put(k, sortKeysDeep(v));
            }
        });
        return m;
    }

    /**
     * SnakeYAML resolves YAML 1.1 booleans, so the {@code on:} key of a function trigger
     * ({@code - on: transcript.ended}) loads as the Boolean {@code true}. In a function document a
     * boolean mapping key is never meant, so {@code true}/{@code false} keys go back to
     * {@code "on"}/{@code "off"} (recursively; values are untouched). Returns a mutable copy.
     */
    public static Object yaml11BooleanKeys(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                String key = k instanceof Boolean b ? (b ? "on" : "off") : String.valueOf(k);
                out.put(key, yaml11BooleanKeys(v));
            });
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(v -> out.add(yaml11BooleanKeys(v)));
            return out;
        }
        return value;
    }
}
