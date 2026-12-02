package com.platform.sync.definition;

import com.platform.domain.ToolKind;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedTool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.platform.sync.definition.DefinitionMaps.mapValue;
import static com.platform.sync.definition.DefinitionMaps.requireId;
import static com.platform.sync.definition.DefinitionMaps.sortKeysDeep;
import static com.platform.sync.definition.DefinitionMaps.str;

/** {@code tools/<slug>/tool.yaml}. */
public final class ToolDefinitionKind implements DefinitionKind {

    @Override
    public String key() {
        return "tool";
    }

    @Override
    public String snapshotType() {
        return "TOOL";
    }

    @Override
    public String directory() {
        return "tools";
    }

    @Override
    public String fileName() {
        return "tool.yaml";
    }

    @Override
    public String label() {
        return "Tool";
    }

    @Override
    public String pluralLabel() {
        return "Tools";
    }

    @Override
    public Class<? extends ParsedEntity> parsedType() {
        return ParsedTool.class;
    }

    @Override
    public List<String> refFields() {
        return List.of("implementation", "param_bindings");
    }

    @Override
    public ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha) {
        String id = requireId(raw, filePath);
        String kindRaw = str(raw.get("kind"));
        ToolKind kind = kindRaw == null ? ToolKind.HTTP : ToolKind.valueOf(kindRaw.toUpperCase(Locale.ROOT));
        return new ParsedTool(id, filePath, blobSha, slugOf(filePath), str(raw.get("description")), kind,
                mapValue(raw.get("json_schema")), mapValue(raw.get("implementation")), mapValue(raw.get("param_bindings")),
                str(raw.get("trigger_guidance")));
    }

    @Override
    public Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        ParsedTool t = (ParsedTool) entity;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.id());
        m.put("description", t.description());
        m.put("kind", t.kind().name());
        m.put("json_schema", sortKeysDeep(t.jsonSchema()));
        m.put("implementation", sortKeysDeep(t.implementationBinding()));
        m.put("param_bindings", sortKeysDeep(t.paramBindings()));
        m.put("trigger_guidance", t.triggerGuidance());
        return m;
    }
}
