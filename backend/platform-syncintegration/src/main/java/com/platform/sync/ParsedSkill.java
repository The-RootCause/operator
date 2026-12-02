package com.platform.sync;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Parsed shape of a skill folder: {@code skills/<slug>/SKILL.md} (YAML frontmatter + markdown body)
 * plus {@code skills/<slug>/references/*.md} (docs/skills.md). Lossless: every frontmatter key and
 * the body are kept as written, so a parse → serialize round trip reproduces the files.
 *
 * @param id           stable identity ({@code id:} in the frontmatter; derived from the slug when absent)
 * @param filePath     the SKILL.md path
 * @param blobSha      SKILL.md's blob sha
 * @param slug         the folder name (authoritative, immutable)
 * @param name         frontmatter {@code name}
 * @param description  frontmatter {@code description}
 * @param allowedTools frontmatter {@code allowed-tools} (tool slugs), in order
 * @param frontmatter  every other frontmatter key, in document order (excludes id/name/description/allowed-tools)
 * @param body         the markdown after the frontmatter, verbatim
 * @param references   reference file name (e.g. {@code pricing.md}) → content, sorted by name
 */
public record ParsedSkill(
        String id,
        String filePath,
        String blobSha,
        String slug,
        String name,
        String description,
        List<String> allowedTools,
        Map<String, Object> frontmatter,
        String body,
        Map<String, String> references
) implements ParsedEntity {

    public ParsedSkill {
        allowedTools = allowedTools == null ? List.of() : List.copyOf(allowedTools);
        frontmatter = frontmatter == null ? new LinkedHashMap<>() : new LinkedHashMap<>(frontmatter);
        body = body == null ? "" : body;
        references = references == null ? new TreeMap<>() : new TreeMap<>(references);
    }
}
