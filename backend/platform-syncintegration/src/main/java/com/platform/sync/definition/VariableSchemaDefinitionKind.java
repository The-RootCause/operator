package com.platform.sync.definition;

import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedVariableSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static com.platform.sync.definition.DefinitionMaps.mapValue;
import static com.platform.sync.definition.DefinitionMaps.str;

/**
 * {@code variables.yaml} — the environment variable schema ({@code {{vars.*}}}), never values:
 * <pre>
 * variables:
 *   API_BASE_URL:
 *     type: string          # string | number | boolean | json (default string)
 *     secret: false
 *     description: Base URL of the orders API
 * </pre>
 * A sync makes the environment's variable keys and secret flags match the file; values stay in
 * Postgres (a newly declared key has no value and is listed as {@code needsValue}).
 */
public final class VariableSchemaDefinitionKind extends SingletonDefinitionKind {

    public static final String PATH = "variables.yaml";
    public static final Set<String> TYPES = Set.of("string", "number", "boolean", "json");

    @Override
    public String path() {
        return PATH;
    }

    @Override
    public String key() {
        return "variables";
    }

    @Override
    public String snapshotType() {
        return "VARIABLES";
    }

    @Override
    public String label() {
        return "Variables";
    }

    @Override
    public String pluralLabel() {
        return "Variables";
    }

    @Override
    public Class<? extends ParsedEntity> parsedType() {
        return ParsedVariableSchema.class;
    }

    @Override
    public List<String> refFields() {
        return List.of();
    }

    public static String normalizeType(String type) {
        String t = type == null || type.isBlank() ? "string" : type.trim().toLowerCase(Locale.ROOT);
        return TYPES.contains(t) ? t : "string";
    }

    @Override
    public ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha) {
        Map<String, ParsedVariableSchema.Declaration> out = new LinkedHashMap<>();
        mapValue(raw.get("variables")).forEach((key, value) -> {
            Map<String, Object> v = mapValue(value);
            Object secret = v.get("secret");
            out.put(String.valueOf(key), new ParsedVariableSchema.Declaration(normalizeType(str(v.get("type"))),
                    Boolean.TRUE.equals(secret) || "true".equalsIgnoreCase(String.valueOf(secret)), str(v.get("description"))));
        });
        return new ParsedVariableSchema(documentId(), PATH, blobSha, out);
    }

    @Override
    public Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        ParsedVariableSchema s = (ParsedVariableSchema) entity;
        Map<String, Object> variables = new TreeMap<>();
        s.variables().forEach((key, d) -> {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("type", normalizeType(d.type()));
            v.put("secret", d.secret());
            if (d.description() != null && !d.description().isBlank()) {
                v.put("description", d.description());
            }
            variables.put(key, v);
        });
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("variables", variables);
        return m;
    }

    /** Variable values never belong in this file, so there is nothing to lint beyond the schema itself. */
    @Override
    public List<String> secretLint(Map<String, Object> raw) {
        return List.of();
    }
}
