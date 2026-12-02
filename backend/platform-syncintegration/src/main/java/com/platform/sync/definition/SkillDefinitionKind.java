package com.platform.sync.definition;

import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedSkill;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Skills (docs/skills.md): {@code skills/<slug>/SKILL.md} — YAML frontmatter ({@code name},
 * {@code description}, optional {@code allowed-tools}, any other keys kept as written) followed by the
 * markdown instructions — plus {@code skills/<slug>/references/<name>.md} companion files.
 *
 * <p>Not a YAML document, so the loader hands {@link #parse} a map of the split document:
 * {@value #FRONTMATTER} (the loaded frontmatter mapping), {@value #BODY} (the text after it) and
 * {@value #REFERENCES} (reference name → content). {@link #toCanonicalMap} returns the same shape;
 * the writer renders it back to files ({@link #files}).
 */
public final class SkillDefinitionKind implements DefinitionKind {

    public static final String FRONTMATTER = "frontmatter";
    public static final String BODY = "body";
    public static final String REFERENCES = "references";
    public static final String REFERENCES_DIR = "references/";

    private static final Pattern REFERENCE_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,99}\\.md$");
    /** Frontmatter keys this platform models; every other key is preserved in {@link ParsedSkill#frontmatter()}. */
    private static final List<String> MODELED_KEYS = List.of("id", "name", "description", "allowed-tools");

    @Override
    public String key() {
        return "skill";
    }

    @Override
    public String snapshotType() {
        return "SKILL";
    }

    @Override
    public String directory() {
        return "skills";
    }

    @Override
    public String fileName() {
        return "SKILL.md";
    }

    @Override
    public String label() {
        return "Skill";
    }

    @Override
    public String pluralLabel() {
        return "Skills";
    }

    @Override
    public boolean yaml() {
        return false;
    }

    @Override
    public Class<? extends ParsedEntity> parsedType() {
        return ParsedSkill.class;
    }

    @Override
    public List<String> refFields() {
        return List.of("allowed-tools");
    }

    @Override
    public String pathPattern() {
        return "^skills/[^/]+/(SKILL\\.md|references/[^/]+\\.md)$";
    }

    /** The reference file name of a companion path, or null for the primary file. */
    public static String referenceName(String path) {
        int i = path.indexOf("/" + REFERENCES_DIR);
        return i < 0 ? null : path.substring(i + 1 + REFERENCES_DIR.length());
    }

    public static boolean validReferenceName(String name) {
        return name != null && REFERENCE_NAME.matcher(name).matches();
    }

    @Override
    @SuppressWarnings("unchecked")
    public ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha) {
        String slug = slugOf(filePath);
        Map<String, Object> fm = raw.get(FRONTMATTER) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        Object rawId = fm.get("id");
        String id = rawId == null || String.valueOf(rawId).isBlank()
                ? UUID.nameUUIDFromBytes(("skill:" + slug).getBytes(StandardCharsets.UTF_8)).toString()
                : String.valueOf(rawId);
        Map<String, Object> extra = new LinkedHashMap<>();
        fm.forEach((k, v) -> {
            if (!MODELED_KEYS.contains(k)) {
                extra.put(k, v);
            }
        });
        Map<String, String> references = new LinkedHashMap<>();
        if (raw.get(REFERENCES) instanceof Map<?, ?> refs) {
            refs.forEach((k, v) -> references.put(String.valueOf(k), v == null ? "" : String.valueOf(v)));
        }
        return new ParsedSkill(id, filePath(slug), blobSha, slug, DefinitionMaps.str(fm.get("name")),
                DefinitionMaps.str(fm.get("description")), allowedTools(fm.get("allowed-tools")), extra,
                raw.get(BODY) == null ? "" : String.valueOf(raw.get(BODY)), references);
    }

    /** {@code allowed-tools}: a space- or comma-separated string (the Agent Skills convention) or a YAML list. */
    public static List<String> allowedTools(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            list.forEach(v -> {
                if (v != null && !String.valueOf(v).isBlank()) {
                    out.add(String.valueOf(v).trim());
                }
            });
        } else if (value != null) {
            for (String token : String.valueOf(value).split("[,\\s]+")) {
                if (!token.isBlank()) {
                    out.add(token.trim());
                }
            }
        }
        return out;
    }

    @Override
    public Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        ParsedSkill s = (ParsedSkill) entity;
        Map<String, Object> fm = new LinkedHashMap<>();
        fm.put("id", s.id());
        fm.put("name", s.name());
        fm.put("description", s.description());
        if (!s.allowedTools().isEmpty()) {
            fm.put("allowed-tools", String.join(" ", s.allowedTools()));
        }
        fm.putAll(s.frontmatter());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(FRONTMATTER, fm);
        out.put(BODY, s.body());
        out.put(REFERENCES, s.references());
        return out;
    }

    /**
     * Every file of a skill folder, path → content, given the rendered SKILL.md: the primary file
     * first, then {@code references/<name>.md} in name order.
     */
    public Map<String, String> files(ParsedSkill skill, String renderedSkillMd) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put(filePath(skill.slug()), renderedSkillMd);
        skill.references().forEach((name, content) -> out.put(directory() + "/" + skill.slug() + "/" + REFERENCES_DIR + name, content));
        return out;
    }
}
