package com.platform.sync.definition;

import com.platform.sync.ParsedEntity;

import java.util.List;
import java.util.Optional;

/**
 * The registry of git-tracked definition kinds — the one list that path matching, parsing,
 * serialization and sync dispatch go through (audit #10). Order matters: it is the order entities
 * are upserted in a sync (definitions an agent refers to first, agents last).
 */
public final class DefinitionKinds {

    public static final StateVariablesDefinitionKind STATE_VARIABLES = new StateVariablesDefinitionKind();
    public static final VariableSchemaDefinitionKind VARIABLES = new VariableSchemaDefinitionKind();
    public static final DefinitionKind TOOL = new ToolDefinitionKind();
    public static final DefinitionKind KNOWLEDGE_BASE = new KnowledgeBaseDefinitionKind();
    public static final DefinitionKind FUNCTION = new FunctionDefinitionKind();
    public static final SkillDefinitionKind SKILL = new SkillDefinitionKind();
    public static final DefinitionKind AGENT = new AgentDefinitionKind();
    public static final ProjectSettingsDefinitionKind PROJECT = new ProjectSettingsDefinitionKind();

    /**
     * Environment-level declarations first (nothing references them by id), then the entity types
     * an agent refers to, agents, and finally {@code project.yaml} (its {@code main_agent} names an agent).
     */
    private static final List<DefinitionKind> ALL = List.of(STATE_VARIABLES, VARIABLES, TOOL, KNOWLEDGE_BASE, FUNCTION, SKILL, AGENT, PROJECT);

    private DefinitionKinds() {
    }

    public static List<DefinitionKind> all() {
        return ALL;
    }

    /** The kind whose files include {@code path} (primary or companion file). */
    public static Optional<DefinitionKind> forPath(String path) {
        return ALL.stream().filter(k -> k.matches(path)).findFirst();
    }

    public static boolean isDefinitionPath(String path) {
        return forPath(path).isPresent();
    }

    /** True for a definition's primary file (not a companion file such as a skill reference). */
    public static boolean isPrimaryPath(String path) {
        return forPath(path).map(k -> k.primaryPath(path).equals(path)).orElse(false);
    }

    public static Optional<DefinitionKind> forKey(String key) {
        return ALL.stream().filter(k -> k.key().equals(key)).findFirst();
    }

    public static Optional<DefinitionKind> forSnapshotType(String snapshotType) {
        return ALL.stream().filter(k -> k.snapshotType().equals(snapshotType)).findFirst();
    }

    public static DefinitionKind forParsed(ParsedEntity entity) {
        return ALL.stream().filter(k -> k.parsedType().isInstance(entity)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No definition kind for " + entity.getClass().getSimpleName()));
    }
}
