package com.platform.sync.serialize;

import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedSkill;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.definition.DefinitionMaps;
import com.platform.sync.definition.SkillDefinitionKind;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Renders a {@link ParsedEntity} (or a plain {@code Map<String,Object>}, for ad hoc writes) to
 * canonical, diff-stable YAML: well-known top-level fields are emitted in a deliberate, fixed
 * order (each {@code DefinitionKind}'s canonical map); any nested free-form map
 * (json schema, implementation binding, chunking config) is recursively
 * key-sorted so the same logical content always serializes identically, and plain scalar style is
 * used so strings aren't quoted unless YAML actually requires it.
 */
public class YamlEntitySerializer {

    /**
     * A fresh {@link Yaml} (and fresh {@link DumperOptions}) per dump, never a shared instance:
     * SnakeYAML's default anchor generator lives on the options object and keeps counting across
     * dumps, and a value referenced twice in one document (the same list instance under two keys)
     * was emitted as an {@code &id001} anchor plus a {@code *id001} alias. Both made the output
     * depend on what had been dumped before, which broke byte-for-byte round-trip comparisons.
     * Aliases are dereferenced, so a shared value is written out in full at every place it occurs.
     * {@code Yaml} isn't thread-safe either, so per-dump instances also make this class safe to share.
     */
    private static Yaml newYaml() {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setDefaultScalarStyle(DumperOptions.ScalarStyle.PLAIN);
        // Block style everywhere, so the only flow collections SnakeYAML emits are empty ones. Pretty
        // flow broke those over two lines ("tools: {", newline, indented "}"); plain flow keeps a
        // declared-empty map or list on one line: "tools: {}" / "[]". Declared-empty (authoritative)
        // vs absent (undeclared) is unchanged: empty maps are still written, null ones still omitted.
        options.setPrettyFlow(false);
        options.setIndent(2);
        options.setWidth(120);
        options.setDereferenceAliases(true);
        return new Yaml(options);
    }

    public YamlEntitySerializer() {
    }

    /** The primary file's content: YAML for YAML kinds, the rendered SKILL.md (frontmatter + body) for a skill. */
    public String toYaml(ParsedEntity entity) {
        if (entity instanceof ParsedSkill skill) {
            return toSkillMarkdown(skill);
        }
        return newYaml().dump(toCanonicalMap(entity));
    }

    /**
     * Every file of the entity, path → content (primary first). One file for YAML kinds; a skill's
     * SKILL.md plus its {@code references/*.md}.
     */
    public Map<String, String> toFiles(ParsedEntity entity) {
        if (entity instanceof ParsedSkill skill) {
            return DefinitionKinds.SKILL.files(skill, toSkillMarkdown(skill));
        }
        return Map.of(entity.filePath(), toYaml(entity));
    }

    /** {@code ---}, the frontmatter (document key order, not sorted), {@code ---}, then the body verbatim. */
    @SuppressWarnings("unchecked")
    private String toSkillMarkdown(ParsedSkill skill) {
        Map<String, Object> canonical = DefinitionKinds.SKILL.toCanonicalMap(skill);
        Map<String, Object> frontmatter = (Map<String, Object>) canonical.get(SkillDefinitionKind.FRONTMATTER);
        LinkedHashMap<String, Object> ordered = new LinkedHashMap<>();
        frontmatter.forEach((k, v) -> {
            if (v != null) {
                ordered.put(k, sortKeysDeep(v));
            }
        });
        return "---\n" + newYaml().dump(ordered) + "---\n" + skill.body();
    }

    public String toYaml(Map<String, Object> genericEntity) {
        return newYaml().dump(sortKeysDeep(genericEntity));
    }

    /** The entity's canonical document, from its {@link com.platform.sync.definition.DefinitionKind}. */
    private Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        return DefinitionKinds.forParsed(entity).toCanonicalMap(entity);
    }

    private static Object sortKeysDeep(Object value) {
        return DefinitionMaps.sortKeysDeep(value);
    }
}
