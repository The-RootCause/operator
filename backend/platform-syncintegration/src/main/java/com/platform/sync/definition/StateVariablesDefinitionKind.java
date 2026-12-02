package com.platform.sync.definition;

import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedStateVariables;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static com.platform.sync.definition.DefinitionMaps.mapValue;
import static com.platform.sync.definition.DefinitionMaps.sortKeysDeep;
import static com.platform.sync.definition.DefinitionMaps.str;

/**
 * {@code state/variables.yaml} — the environment's state variable declarations:
 * <pre>
 * variables:
 *   order_id:
 *     type: STRING          # STRING | NUMBER | BOOLEAN | OBJECT | ARRAY (default STRING)
 *     description: The order being discussed
 *     default: null         # optional; present = declared default (null included)
 * </pre>
 * The file is the whole set: a sync makes {@code state_variable_declarations} match it exactly.
 */
public final class StateVariablesDefinitionKind extends SingletonDefinitionKind {

    public static final String PATH = "state/variables.yaml";

    @Override
    public String path() {
        return PATH;
    }

    @Override
    public String key() {
        return "stateVariables";
    }

    @Override
    public String snapshotType() {
        return "STATE_VARIABLES";
    }

    @Override
    public String label() {
        return "State variables";
    }

    @Override
    public String pluralLabel() {
        return "State variables";
    }

    @Override
    public Class<? extends ParsedEntity> parsedType() {
        return ParsedStateVariables.class;
    }

    @Override
    public List<String> refFields() {
        return List.of();
    }

    @Override
    public ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha) {
        Map<String, ParsedStateVariables.Declaration> out = new LinkedHashMap<>();
        mapValue(raw.get("variables")).forEach((key, value) -> {
            Map<String, Object> v = mapValue(value);
            String type = str(v.get("type"));
            out.put(String.valueOf(key), new ParsedStateVariables.Declaration(
                    type == null || type.isBlank() ? "STRING" : type.toUpperCase(Locale.ROOT),
                    str(v.get("description")), v.containsKey("default"), v.get("default")));
        });
        return new ParsedStateVariables(documentId(), PATH, blobSha, out);
    }

    @Override
    public Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        ParsedStateVariables s = (ParsedStateVariables) entity;
        Map<String, Object> variables = new TreeMap<>();
        s.variables().forEach((key, d) -> {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("type", d.type());
            if (d.description() != null && !d.description().isBlank()) {
                v.put("description", d.description());
            }
            if (d.hasDefault()) {
                v.put("default", sortKeysDeep(d.defaultValue()));
            }
            variables.put(key, v);
        });
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("variables", variables);
        return m;
    }
}
