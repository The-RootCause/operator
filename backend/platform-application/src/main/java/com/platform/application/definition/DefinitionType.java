package com.platform.application.definition;

import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKind;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The persistence half of a git-tracked definition type (audit #10): every per-type operation the
 * platform performs on the Postgres index, behind one interface. The pure half (paths, parse,
 * canonical document) is {@link #kind()}. Implementations are Spring beans collected by
 * {@link DefinitionTypeRegistry}; sync (git push, resync, and the gitless virtual repository),
 * version ids and conflict lookups iterate the registry instead of switching over types — a new
 * type is one {@code DefinitionKind} plus one {@code DefinitionType}.
 * {@code DefinitionTypeRegistryTest} checks every registered type implements every hook.
 *
 * <p>Fork, diff and merge need no per-type hook: they work on the files and their canonical
 * documents (git branches, or the gitless virtual repository — docs/gitless.md), and reach the
 * index only through {@link #upsert} / {@link #deleteByFilePath}.
 */
public interface DefinitionType {

    DefinitionKind kind();

    default String key() {
        return kind().key();
    }

    default String snapshotType() {
        return kind().snapshotType();
    }

    /** Every stored file path of this type in the environment (to detect files deleted from the branch). */
    Set<String> filePaths(UUID environmentId);

    /** Deletes the row stored at {@code filePath} (dependent rows cascade); whether one existed. */
    boolean deleteByFilePath(UUID environmentId, String filePath);

    /** The stored file path of one entity, for conflict lookups. */
    Optional<String> filePathOf(UUID entityId);

    /** Index row id by primary file path, for every entity of this type in the environment. */
    Map<String, UUID> idsByPath(UUID environmentId);

    /** Upserts the row matching {@code parsed} (environment + slug) from a synced file. */
    void upsert(UUID environmentId, ParsedEntity parsed, String commitSha);

    /**
     * One {@code <tag>:<id>:<version>} line per entity, for the environment's content version id
     * ({@code EnvironmentVersionResolver}); version = the file's blob sha (git or gitless).
     */
    List<String> versionLines(UUID environmentId);
}
