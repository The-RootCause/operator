package com.platform.sync;

import java.util.Map;

/**
 * Parses one git-tracked config file's contents into a {@link ParsedEntity}. Implemented by
 * {@code platform-github-sync} (or the backend, for reuse at propose-time validation), keyed off
 * the file's path so a single implementation can dispatch across
 * every {@link com.platform.sync.definition.DefinitionKind} in {@link com.platform.sync.definition.DefinitionKinds}.
 */
public interface ConfigFileParser {

    ParsedEntity parse(String filePath, String yamlContent);

    /**
     * Parses a definition whose kind spans several files (a skill: SKILL.md + references): {@code
     * filePath} is the primary file, {@code companions} maps each companion path to its content.
     * Single-file kinds ignore {@code companions}.
     */
    default ParsedEntity parse(String filePath, String content, Map<String, String> companions) {
        return parse(filePath, content);
    }
}
