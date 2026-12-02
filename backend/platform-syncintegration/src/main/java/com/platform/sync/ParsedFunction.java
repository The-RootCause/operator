package com.platform.sync;

import java.util.Map;

/**
 * Parsed shape of a {@code functions/<slug>/function.yaml} file (docs/functions.md): a small,
 * deterministic step pipeline. The slug is the folder name (authoritative, like every other
 * entity); {@code definition} is the whole document minus the stable {@code id}, as a plain
 * nested-map tree ({@code slug}, {@code name}, {@code description}, {@code params},
 * {@code triggers}, {@code startStepId}, {@code steps}).
 *
 * @param id         stable identity, independent of filename/slug
 * @param filePath   path this was parsed from
 * @param blobSha    blob sha this was parsed from
 * @param slug       current filename-derived slug
 * @param definition the function definition
 */
public record ParsedFunction(
        String id,
        String filePath,
        String blobSha,
        String slug,
        Map<String, Object> definition
) implements ParsedEntity {
}
