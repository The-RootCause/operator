package com.platform.sync.diff;

import com.platform.domain.GitRef;
import com.platform.sync.ConfigFileParser;
import com.platform.sync.ConflictKind;
import com.platform.sync.ConflictNotification;
import com.platform.sync.ConflictNotificationPort;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import com.platform.sync.parsing.YamlConfigFileParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Catches the two classes of cross-branch conflict a plain git text merge can't see, by matching
 * entities across the merge-base/source-tip/target-tip trees on their stable {@link ParsedEntity#id()}
 * rather than their file path:
 * <ul>
 *   <li>the same entity id renamed to two different paths on each branch, and</li>
 *   <li>deleted on one branch while edited on the other.</li>
 * </ul>
 * Findings are pushed through {@link ConflictNotificationPort} — this service doesn't return them
 * as a "the caller must remember to notify" afterthought, notification IS the delivery mechanism.
 *
 * <p>Provider-neutral: {@link #parseEntitiesAtTree} resolves a {@link GitProviderPort} per call
 * (via {@link GitProviderRegistry}, keyed off {@link GitRef#provider()} — same pattern
 * {@code EnvironmentResyncService} already uses) and snapshots a tree via
 * {@link GitProviderPort#listTrackedFiles}/{@link GitProviderPort#getFileContent}, both of which
 * accept an arbitrary commit sha in their {@code branch} parameter on every adapter (confirmed for
 * GitHub in {@code GitHubProviderAdapter}'s own javadoc, and for Gitea — its Trees API is
 * {@code GET .../git/trees/{sha}?recursive=true}, the path segment literally named {@code sha}) —
 * no dedicated "read at arbitrary sha" port method was needed.
 */
public class SemanticDiffService {

    private final GitProviderRegistry gitProviderRegistry;
    private final ConfigFileParser configFileParser;
    private final ConflictNotificationPort conflictNotificationPort;

    public SemanticDiffService(GitProviderRegistry gitProviderRegistry, ConfigFileParser configFileParser,
                                ConflictNotificationPort conflictNotificationPort) {
        this.gitProviderRegistry = gitProviderRegistry;
        this.configFileParser = configFileParser;
        this.conflictNotificationPort = conflictNotificationPort;
    }

    public List<ConflictNotification> diff(UUID environmentId, GitRef source, GitRef target, String mergeBaseSha) {
        GitProviderPort port = gitProviderRegistry.forProvider(target.provider());
        GitRepoRef repo = new GitRepoRef(target.repoOwner(), target.repoName());

        Map<String, ParsedEntity> baseEntities = parseEntitiesAtTree(port, repo, mergeBaseSha);
        Map<String, ParsedEntity> sourceEntities = parseEntitiesAtTree(port, repo, source.commitSha());
        Map<String, ParsedEntity> targetEntities = parseEntitiesAtTree(port, repo, target.commitSha());

        List<ConflictNotification> findings = new ArrayList<>();
        for (Map.Entry<String, ParsedEntity> baseEntry : baseEntities.entrySet()) {
            String id = baseEntry.getKey();
            ParsedEntity base = baseEntry.getValue();
            ParsedEntity onSource = sourceEntities.get(id);
            ParsedEntity onTarget = targetEntities.get(id);

            boolean deletedOnSource = onSource == null;
            boolean deletedOnTarget = onTarget == null;
            boolean editedOnSource = onSource != null && !onSource.blobSha().equals(base.blobSha());
            boolean editedOnTarget = onTarget != null && !onTarget.blobSha().equals(base.blobSha());
            boolean renamedOnSource = onSource != null && !onSource.filePath().equals(base.filePath());
            boolean renamedOnTarget = onTarget != null && !onTarget.filePath().equals(base.filePath());

            if (deletedOnSource && editedOnTarget) {
                findings.add(raise(environmentId, id, base, onTarget, base.blobSha(), null, onTarget.blobSha()));
            } else if (deletedOnTarget && editedOnSource) {
                findings.add(raise(environmentId, id, base, onSource, base.blobSha(), onSource.blobSha(), null));
            } else if (renamedOnSource && renamedOnTarget && !onSource.filePath().equals(onTarget.filePath())) {
                findings.add(raise(environmentId, id, base, onSource, base.blobSha(), onSource.blobSha(), onTarget.blobSha()));
            }
        }

        findings.forEach(conflictNotificationPort::notifyConflict);
        return findings;
    }

    private ConflictNotification raise(UUID environmentId, String stableId, ParsedEntity base, ParsedEntity representative,
                                        String baseSha, String oursSha, String theirsSha) {
        return new ConflictNotification(
                environmentId,
                entityType(base),
                entityIdFrom(stableId),
                ConflictKind.SEMANTIC_CONFLICT,
                baseSha,
                oursSha,
                theirsSha);
    }

    /** The registry key ({@code agent}, {@code tool}, {@code knowledgeBase}, …) — the same entity type the rest of the platform records. */
    private static String entityType(ParsedEntity entity) {
        return DefinitionKinds.forParsed(entity).key();
    }

    /**
     * {@link ConflictNotification#entityId()} is a {@link UUID}, but a {@link ParsedEntity}'s
     * stable {@code id} is just a string (this platform's convention is that it IS a UUID, but
     * that's owned by the schema, not this module). If it happens not to parse as one, falls back
     * to a deterministic name-based UUID so a given stable id always maps to the same
     * {@link ConflictNotification#entityId()} — the real mapping to a row id is
     * platform-persistence's job at upsert time.
     */
    private static UUID entityIdFrom(String stableId) {
        try {
            return UUID.fromString(stableId);
        } catch (IllegalArgumentException notAUuid) {
            return UUID.nameUUIDFromBytes(stableId.getBytes(StandardCharsets.UTF_8));
        }
    }

    private Map<String, ParsedEntity> parseEntitiesAtTree(GitProviderPort port, GitRepoRef repo, String sha) {
        Map<String, ParsedEntity> byId = new HashMap<>();
        List<String> trackedPaths = port.listTrackedFiles(repo, sha).stream()
                .filter(DefinitionKinds::isPrimaryPath)
                .toList();
        for (String path : trackedPaths) {
            Optional<GitFileContent> content = port.getFileContent(repo, path, sha);
            if (content.isEmpty()) {
                // Race between listTrackedFiles and getFileContent at the same pinned sha should be
                // impossible in practice (a commit's tree is immutable), but tolerate it the same
                // way EnvironmentResyncService does for a live branch read rather than throwing.
                continue;
            }
            ParsedEntity parsed = configFileParser.parse(path, content.get().content());
            byId.put(parsed.id(), parsed);
        }
        return byId;
    }
}
