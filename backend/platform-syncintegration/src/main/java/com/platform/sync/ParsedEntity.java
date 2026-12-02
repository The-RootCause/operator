package com.platform.sync;

/**
 * Result of parsing one git-tracked config file. Every variant carries a stable {@code id} field
 * independent of filename/slug — required by the merge engine's semantic rename-detection, which
 * diffs trees by this id rather than by path to tell a rename apart from a delete+create.
 */
public sealed interface ParsedEntity permits ParsedAgent, ParsedTool, ParsedKnowledgeBase, ParsedFunction, ParsedSkill,
        ParsedStateVariables, ParsedVariableSchema, ParsedProjectSettings {

    /** Stable identity of the entity, independent of its current filename/slug. */
    String id();

    /** Path of the file this was parsed from, e.g. {@code agents/support-bot/agent.yaml}. */
    String filePath();

    /** The blob sha of the file this was parsed from, for {@code STALE_BASE} precondition checks. */
    String blobSha();
}
