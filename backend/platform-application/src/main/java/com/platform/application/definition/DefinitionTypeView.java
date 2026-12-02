package com.platform.application.definition;

import com.platform.sync.definition.DefinitionKind;

/**
 * {@code GET /api/v1/definition-types}: one registered definition type, so clients (the merge
 * view, changed-resource lists) map repository paths to types without a hard-coded table.
 *
 * @param key          {@code agent}, {@code tool}, {@code knowledgeBase}, {@code function}, {@code skill}
 * @param snapshotType {@code AGENT}, {@code TOOL}, {@code KNOWLEDGE_BASE}, {@code FUNCTION}, {@code SKILL}
 * @param directory    top-level repository directory
 * @param fileName     the primary file inside {@code <directory>/<slug>/}
 * @param pathPattern  regex matching every repository file of the type (primary and companion files)
 */
public record DefinitionTypeView(String key, String snapshotType, String directory, String fileName, String label,
                                 String pluralLabel, String pathPattern) {

    public static DefinitionTypeView of(DefinitionKind kind) {
        return new DefinitionTypeView(kind.key(), kind.snapshotType(), kind.directory(), kind.fileName(), kind.label(),
                kind.pluralLabel(), kind.pathPattern());
    }
}
