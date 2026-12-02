package com.platform.sync.definition;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Small helpers shared by the {@link DefinitionKind} implementations to read/write plain YAML maps. */
public final class DefinitionMaps {

    private DefinitionMaps() {
    }

    public static String requireId(Map<String, Object> raw, String filePath) {
        Object id = raw.get("id");
        if (!(id instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("Missing required stable 'id' field in " + filePath);
        }
        return s;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> castMap(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    public static Map<String, Object> mapValue(Object o) {
        return o instanceof Map<?, ?> m ? castMap(m) : Map.of();
    }

    public static List<String> stringList(Object o) {
        if (o instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    public static String str(Object o) {
        return o == null ? null : o.toString();
    }

    /** Recursively key-sorted copy (lists keep their order) so equal content always serializes identically. */
    public static Object sortKeysDeep(Object value) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), sortKeysDeep(entry.getValue()));
            }
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(v -> out.add(sortKeysDeep(v)));
            return out;
        }
        return value;
    }
}
