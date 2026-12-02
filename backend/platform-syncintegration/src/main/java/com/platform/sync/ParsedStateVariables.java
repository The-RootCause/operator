package com.platform.sync;

import java.util.Map;

/**
 * {@code state/variables.yaml}: the environment's state variable declarations ({@code {{state.*}}}),
 * key → declaration. Metadata only, never live conversation state.
 */
public record ParsedStateVariables(
        String id,
        String filePath,
        String blobSha,
        Map<String, Declaration> variables
) implements ParsedEntity {

    /**
     * @param type         {@code STRING}, {@code NUMBER}, {@code BOOLEAN}, {@code OBJECT} or {@code ARRAY}
     * @param hasDefault   whether the file sets {@code default:} (a {@code null} default is a real value)
     * @param defaultValue the declared default (plain YAML value)
     */
    public record Declaration(String type, String description, boolean hasDefault, Object defaultValue) {
    }
}
