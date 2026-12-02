package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.sync.definition.DefinitionKinds;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * One entity's diff result, in merge-direction {@code source}/{@code target} terms (see
 * {@link GitlessDiffService}'s javadoc for the full decision table that produces this).
 *
 * @param targetEntityId the entity's id in the TARGET environment — null only for {@link
 *                        GitlessDiffAction#ADDED} (no target-side row/mapping exists yet).
 * @param sourceEntityId the entity's id in the SOURCE environment — always present; for {@link
 *                        GitlessDiffAction#DELETED} the source-side row no longer exists, but the id
 *                        is still the one the snapshot recorded.
 * @param baseContent    the merge-base document — null for {@link GitlessDiffAction#ADDED}
 *                        (no snapshot row exists for a fresh entity).
 * @param targetContent  the target's CURRENT content — null if the target-side row doesn't exist
 *                        (e.g. {@link GitlessDiffAction#ADDED}, or the target side of a {@link
 *                        GitlessDiffAction#DELETED} entry... except DELETED means target still HAS
 *                        the row being removed, so this is non-null there; null only when the
 *                        target-side row is genuinely absent).
 * @param sourceContent  the source's CURRENT content — null if the source-side row doesn't exist
 *                        (e.g. the source side of a {@link GitlessDiffAction#DELETED} entry).
 * @param mergedContent  only for a {@link GitlessDiffAction#MODIFIED} produced by a field-level
 *                        3-way merge (both sides changed, but different fields): the content the
 *                        target must end up with. Null for a plain fast-forward, where the target
 *                        simply takes the source's content. For a {@link GitlessDiffAction#CONFLICT}
 *                        between two edits: every non-conflicting field merged, with the target's
 *                        value for each conflicting one (the starting point of a resolution).
 * @param conflicts      only for {@link GitlessDiffAction#CONFLICT}: what conflicts — one entry per
 *                        field / relation entry changed differently on both sides, or one
 *                        {@link GitlessFieldMerge#WHOLE_ENTITY} entry when one side deleted the entity
 *                        the other changed. Empty for every other action.
 */
public record GitlessEntityDiff(
        /* The definition type's snapshot key (AGENT, TOOL, KNOWLEDGE_BASE, FUNCTION, SKILL). */
        String entityType,
        GitlessDiffAction action,
        String slug,
        UUID targetEntityId,
        UUID sourceEntityId,
        JsonNode baseContent,
        JsonNode targetContent,
        JsonNode sourceContent,
        JsonNode mergedContent,
        List<GitlessFieldMerge.FieldConflict> conflicts) {

    public GitlessEntityDiff {
        conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
    }

    public GitlessEntityDiff(String entityType, GitlessDiffAction action, String slug,
                             UUID targetEntityId, UUID sourceEntityId, JsonNode baseContent,
                             JsonNode targetContent, JsonNode sourceContent, JsonNode mergedContent) {
        this(entityType, action, slug, targetEntityId, sourceEntityId, baseContent, targetContent, sourceContent, mergedContent, List.of());
    }

    public GitlessEntityDiff(String entityType, GitlessDiffAction action, String slug,
                             UUID targetEntityId, UUID sourceEntityId, JsonNode baseContent,
                             JsonNode targetContent, JsonNode sourceContent) {
        this(entityType, action, slug, targetEntityId, sourceEntityId, baseContent, targetContent, sourceContent, null, List.of());
    }

    /** {@code agent} / {@code tool} / {@code knowledge_base} — the label prefix {@link GitlessDiffService#describe} uses. */
    public String typeLabel() {
        return entityType.toLowerCase(Locale.ROOT);
    }

    /** The definition's primary file path ({@code kind.filePath(slug)}). */
    public String path() {
        return DefinitionKinds.forSnapshotType(entityType).orElseThrow().filePath(slug);
    }
}
