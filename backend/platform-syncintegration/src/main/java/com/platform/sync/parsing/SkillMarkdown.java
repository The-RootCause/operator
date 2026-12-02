package com.platform.sync.parsing;

import com.platform.sync.definition.SkillDefinitionKind;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Splits a {@code SKILL.md} into its YAML frontmatter (between the leading {@code ---} line and the
 * next {@code ---} line) and its markdown body. The body is kept byte-for-byte (everything after the
 * closing fence line), so a parse → render round trip is lossless.
 */
public final class SkillMarkdown {

    private SkillMarkdown() {
    }

    /** The split document as {@link SkillDefinitionKind#parse}'s raw map (without references). */
    public static Map<String, Object> split(String content) {
        String text = content == null ? "" : content;
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        String normalized = text.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) {
            throw new IllegalArgumentException("SKILL.md must start with a YAML frontmatter block (a '---' line)");
        }
        int close = normalized.indexOf("\n---", 3);
        while (close >= 0) {
            int lineEnd = close + 4;
            if (lineEnd == normalized.length() || normalized.charAt(lineEnd) == '\n') {
                break;
            }
            close = normalized.indexOf("\n---", close + 1);
        }
        if (close < 0) {
            throw new IllegalArgumentException("SKILL.md frontmatter is not closed (no second '---' line)");
        }
        String yaml = normalized.substring(4, close + 1);
        int bodyStart = Math.min(normalized.length(), close + 5);
        Object loaded = new Yaml(new LoaderOptions()).load(yaml);
        if (loaded != null && !(loaded instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("SKILL.md frontmatter must be a YAML mapping");
        }
        Map<String, Object> frontmatter = new LinkedHashMap<>();
        if (loaded instanceof Map<?, ?> m) {
            m.forEach((k, v) -> frontmatter.put(String.valueOf(k), v));
        }
        out.put(SkillDefinitionKind.FRONTMATTER, frontmatter);
        out.put(SkillDefinitionKind.BODY, normalized.substring(bodyStart));
        return out;
    }
}
