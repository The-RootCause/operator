package com.platform.sync.definition;

import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedProjectSettings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.platform.sync.definition.DefinitionMaps.str;

/**
 * {@code project.yaml} — environment-level settings of the branch:
 * <pre>
 * main_agent: oracle      # the environment's main agent, by slug
 * </pre>
 * Applied after every agent (last in the registry order) so the slug resolves.
 */
public final class ProjectSettingsDefinitionKind extends SingletonDefinitionKind {

    public static final String PATH = "project.yaml";

    @Override
    public String path() {
        return PATH;
    }

    @Override
    public String key() {
        return "project";
    }

    @Override
    public String snapshotType() {
        return "PROJECT";
    }

    @Override
    public String label() {
        return "Project settings";
    }

    @Override
    public String pluralLabel() {
        return "Project settings";
    }

    @Override
    public Class<? extends ParsedEntity> parsedType() {
        return ParsedProjectSettings.class;
    }

    @Override
    public List<String> refFields() {
        return List.of("main_agent");
    }

    @Override
    public ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha) {
        String mainAgent = str(raw.get("main_agent"));
        return new ParsedProjectSettings(documentId(), PATH, blobSha, mainAgent == null || mainAgent.isBlank() ? null : mainAgent.trim());
    }

    @Override
    public Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        ParsedProjectSettings p = (ParsedProjectSettings) entity;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("main_agent", p.mainAgent());
        return m;
    }
}
