package com.platform.sync.parsing;

import com.platform.sync.ConfigFileParser;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.definition.SkillDefinitionKind;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Parses a git-tracked definition file: finds its {@link DefinitionKind} by path in the
 * {@link DefinitionKinds} registry, loads the YAML and hands the mapping to that kind's
 * {@link DefinitionKind#parse}. Each kind documents its own document shape (agent.yaml, tool.yaml,
 * kb.yaml, function.yaml…); every variant requires a non-blank top-level {@code id} field.
 *
 * <p>The file's blob sha isn't a parameter of {@link ConfigFileParser#parse}, so it's computed from
 * content via {@link GitBlobShaCalculator} — the exact value the git provider reports for it.
 */
public class YamlConfigFileParser implements ConfigFileParser {

    /** True if {@code filePath} belongs to a registered definition kind. */
    public static boolean isConfigFilePath(String filePath) {
        return DefinitionKinds.isDefinitionPath(filePath);
    }

    @Override
    public ParsedEntity parse(String filePath, String content) {
        return parse(filePath, content, Map.of());
    }

    /**
     * A non-YAML kind (a skill's SKILL.md) is split into frontmatter + body ({@link SkillMarkdown})
     * and gets its companion files ({@code references/*.md}) as reference name → content.
     */
    @Override
    public ParsedEntity parse(String filePath, String content, Map<String, String> companions) {
        DefinitionKind kind = DefinitionKinds.forPath(filePath)
                .orElseThrow(() -> new IllegalArgumentException("Unrecognized config file path convention: " + filePath));
        if (!kind.primaryPath(filePath).equals(filePath)) {
            throw new IllegalArgumentException(filePath + " is part of " + kind.primaryPath(filePath) + "; parse that file instead");
        }
        String blobSha = GitBlobShaCalculator.compute(content);
        if (kind.yaml()) {
            return kind.parse(filePath, loadMap(content), blobSha);
        }
        Map<String, Object> raw = new LinkedHashMap<>(SkillMarkdown.split(content));
        Map<String, String> references = new TreeMap<>();
        if (companions != null) {
            companions.forEach((path, text) -> {
                String name = SkillDefinitionKind.referenceName(path);
                if (name != null && kind.primaryPath(path).equals(filePath)) {
                    references.put(name, text == null ? "" : text);
                }
            });
        }
        raw.put(SkillDefinitionKind.REFERENCES, references);
        return kind.parse(filePath, raw, blobSha);
    }

    /** A fresh loader per call ({@link Yaml} isn't thread-safe). */
    static Map<String, Object> loadMap(String yamlContent) {
        Object loaded = new Yaml(new LoaderOptions()).load(yamlContent);
        if (loaded == null) {
            return Map.of();
        }
        if (!(loaded instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("Expected a YAML mapping at the document root");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) m;
        return map;
    }
}
