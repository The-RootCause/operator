package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.definition.DefinitionTypeRegistry;
import com.platform.application.gitless.DefinitionDocuments;
import com.platform.application.gitless.GitlessRepositoryService;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentMergeBaseEntity;
import com.platform.persistence.jpa.repository.EnvironmentMergeBaseRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The read side of the gitless merge engine: a 3-way diff of two environments' virtual repositories
 * against their merge base, per definition (primary file path), on canonical documents — the same
 * document model a git branch holds ({@link DefinitionDocuments}; docs/gitless.md).
 *
 * <p><b>Merge base</b>: two gitless environments are comparable when one was forked from the other
 * ({@code environments.forked_from_environment_id}, or merge-base rows for the pair). The
 * {@code environment_merge_bases} rows of the pair (child, parent) hold, per path, the canonical
 * document both sides last agreed on: taken at fork time, advanced by every merge
 * ({@link #advanceMergeBase}). Merging works in both directions.
 *
 * <p><b>3-way decision</b> per path (symmetric in source/target, see {@link #decide}), comparing each
 * side's document with the base:
 * <ul>
 *   <li>source unchanged → nothing to bring over;</li>
 *   <li>source changed, target unchanged → {@code MODIFIED} (fast-forward);</li>
 *   <li>both changed to the same document → nothing; differently → field-level 3-way merge
 *       ({@link GitlessFieldMerge}: relation-like fields per entry): {@code MODIFIED} with the merged
 *       document, or {@code CONFLICT} when the same field / entry changed differently;</li>
 *   <li>source deleted, target unchanged → {@code DELETED}; source deleted, target changed, or
 *       target deleted, source changed → {@code CONFLICT} (whole definition);</li>
 *   <li>no base: present only on the source → {@code ADDED}; on both sides with different documents
 *       → an add/add {@code CONFLICT} (every differing field); identical → nothing.</li>
 * </ul>
 * Entries carry the index row ids of both sides (for the conflict rows and the preview) and the
 * definition's slug; the path is {@code kind.filePath(slug)}.
 */
@Service
public class GitlessDiffService {

    private final GitlessRepositoryService repositories;
    private final DefinitionTypeRegistry definitionTypes;
    private final EnvironmentMergeBaseRepository mergeBases;
    private final EnvironmentRepository environments;

    public GitlessDiffService(GitlessRepositoryService repositories, DefinitionTypeRegistry definitionTypes,
                              EnvironmentMergeBaseRepository mergeBases, EnvironmentRepository environments) {
        this.repositories = repositories;
        this.definitionTypes = definitionTypes;
        this.mergeBases = mergeBases;
        this.environments = environments;
    }

    /** Which side of a merge is the fork child (whose merge-base rows the pair uses). */
    public record ForkRelationship(UUID sourceEnvironmentId, UUID targetEnvironmentId, boolean sourceIsChild) {

        public UUID childEnvironmentId() {
            return sourceIsChild ? sourceEnvironmentId : targetEnvironmentId;
        }

        public UUID parentEnvironmentId() {
            return sourceIsChild ? targetEnvironmentId : sourceEnvironmentId;
        }
    }

    /**
     * @throws IllegalArgumentException if neither environment was forked from the other (a clean 400,
     *                                   the gitless equivalent of git requiring a shared history)
     */
    public ForkRelationship resolveForkRelationship(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        if (isChildOf(sourceEnvironmentId, targetEnvironmentId)) {
            return new ForkRelationship(sourceEnvironmentId, targetEnvironmentId, true);
        }
        if (isChildOf(targetEnvironmentId, sourceEnvironmentId)) {
            return new ForkRelationship(sourceEnvironmentId, targetEnvironmentId, false);
        }
        throw new IllegalArgumentException(
                "These two environments have no direct fork relationship — gitless merge requires one "
                        + "to have been forked directly from the other.");
    }

    private boolean isChildOf(UUID child, UUID parent) {
        boolean lineage = environments.findById(child).map(EnvironmentEntity::getForkedFromEnvironmentId)
                .map(parent::equals).orElse(false);
        return lineage || !mergeBases.findByChildEnvironmentIdAndParentEnvironmentId(child, parent).isEmpty();
    }

    /**
     * Every environment directly fork-related to {@code environmentId}: {@code PARENT} (it was forked
     * from it) first, then {@code CHILD} (forked from it).
     */
    public Map<UUID, String> forkRelatives(UUID environmentId) {
        Map<UUID, String> relatives = new LinkedHashMap<>();
        environments.findById(environmentId).map(EnvironmentEntity::getForkedFromEnvironmentId)
                .ifPresent(parent -> relatives.put(parent, "PARENT"));
        mergeBases.findByChildEnvironmentId(environmentId).forEach(b -> relatives.putIfAbsent(b.getParentEnvironmentId(), "PARENT"));
        environments.findByForkedFromEnvironmentId(environmentId).forEach(e -> relatives.putIfAbsent(e.getId(), "CHILD"));
        mergeBases.findByParentEnvironmentId(environmentId).forEach(b -> relatives.putIfAbsent(b.getChildEnvironmentId(), "CHILD"));
        relatives.remove(environmentId);
        return relatives;
    }

    public GitlessDiffResult diff(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        return diff(resolveForkRelationship(sourceEnvironmentId, targetEnvironmentId));
    }

    public GitlessDiffResult diff(ForkRelationship rel) {
        Map<String, DefinitionDocuments.Definition> source = repositories.definitions(rel.sourceEnvironmentId());
        Map<String, DefinitionDocuments.Definition> target = repositories.definitions(rel.targetEnvironmentId());
        Map<String, JsonNode> base = bases(rel);
        Map<String, UUID> sourceIds = definitionTypes.idsByPath(rel.sourceEnvironmentId());
        Map<String, UUID> targetIds = definitionTypes.idsByPath(rel.targetEnvironmentId());

        TreeSet<String> paths = new TreeSet<>(Comparator
                .comparingInt((String p) -> DefinitionKinds.all().indexOf(DefinitionKinds.forPath(p).orElseThrow()))
                .thenComparing(Comparator.naturalOrder()));
        paths.addAll(source.keySet());
        paths.addAll(target.keySet());
        base.keySet().stream().filter(p -> DefinitionKinds.forPath(p).isPresent()).forEach(paths::add);

        List<GitlessEntityDiff> entries = new ArrayList<>();
        for (String path : paths) {
            DefinitionKind kind = DefinitionKinds.forPath(path).orElseThrow();
            JsonNode b = base.get(path);
            JsonNode s = document(source.get(path));
            JsonNode t = document(target.get(path));
            GitlessEntityDiff entry = entry(kind, kind.slugOf(path), b, s, t, targetIds.get(path), sourceIds.get(path));
            if (entry != null) {
                entries.add(entry);
            }
        }
        return new GitlessDiffResult(rel.sourceEnvironmentId(), rel.targetEnvironmentId(), entries);
    }

    /**
     * How far the two sides have moved apart since their merge base, with git's meaning but counted
     * in definitions instead of commits:
     * <ul>
     *   <li>{@code aheadBy}: definitions the SOURCE changed since the merge base (added, modified or
     *       deleted);</li>
     *   <li>{@code behindBy}: definitions the TARGET changed since the merge base;</li>
     *   <li>{@code diverged}: both are non-zero (each side has changes the other lacks).</li>
     * </ul>
     * A definition both sides changed counts on both sides, also when the changes don't conflict or
     * are identical (two commits making the same edit are still one ahead and one behind in git).
     * Unlike {@link #diff}, this does not depend on what a merge would do: a conflicting change, or a
     * change the other side already holds, is still a change on that side.
     */
    public record Divergence(int aheadBy, int behindBy) {

        public boolean diverged() {
            return aheadBy > 0 && behindBy > 0;
        }
    }

    /** {@link Divergence} of the relationship's source vs. target against the pair's merge base. */
    public Divergence divergence(ForkRelationship rel) {
        return divergence(bases(rel), documents(repositories.definitions(rel.sourceEnvironmentId())),
                documents(repositories.definitions(rel.targetEnvironmentId())));
    }

    /**
     * {@link Divergence} of two environments: against their merge base when one was forked from the
     * other, otherwise with no shared history (every definition that differs counts on each side
     * that has it).
     */
    public Divergence divergence(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        boolean related = isChildOf(sourceEnvironmentId, targetEnvironmentId) || isChildOf(targetEnvironmentId, sourceEnvironmentId);
        Map<String, JsonNode> base = related ? bases(resolveForkRelationship(sourceEnvironmentId, targetEnvironmentId)) : Map.of();
        return divergence(base, documents(repositories.definitions(sourceEnvironmentId)),
                documents(repositories.definitions(targetEnvironmentId)));
    }

    /** Pure counting over canonical documents by primary path (see {@link Divergence}). */
    static Divergence divergence(Map<String, JsonNode> base, Map<String, JsonNode> source, Map<String, JsonNode> target) {
        TreeSet<String> paths = new TreeSet<>(source.keySet());
        paths.addAll(target.keySet());
        base.keySet().stream().filter(p -> DefinitionKinds.forPath(p).isPresent()).forEach(paths::add);
        int ahead = 0;
        int behind = 0;
        for (String path : paths) {
            JsonNode b = base.get(path);
            JsonNode s = source.get(path);
            JsonNode t = target.get(path);
            if (changedSinceBase(b, s, t)) {
                ahead++;
            }
            if (changedSinceBase(b, t, s)) {
                behind++;
            }
        }
        return new Divergence(ahead, behind);
    }

    /**
     * Whether {@code side} changed the definition since {@code base}: with a base, it differs from it
     * or was deleted; without one, it created the definition, unless the other side created the
     * identical document (already converged).
     */
    private static boolean changedSinceBase(JsonNode base, JsonNode side, JsonNode other) {
        if (base != null) {
            return side == null || !sameContent(side, base);
        }
        return side != null && (other == null || !sameContent(side, other));
    }

    private static Map<String, JsonNode> documents(Map<String, DefinitionDocuments.Definition> definitions) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        definitions.forEach((path, definition) -> out.put(path, definition.document()));
        return out;
    }

    /** The diff entry for one definition, or null when the merge has nothing to do for it. */
    static GitlessEntityDiff entry(DefinitionKind kind, String slug, JsonNode base, JsonNode source, JsonNode target,
                                   UUID targetId, UUID sourceId) {
        String type = kind.snapshotType();
        if (base == null) {
            if (source == null) {
                return null;
            }
            if (target == null) {
                return new GitlessEntityDiff(type, GitlessDiffAction.ADDED, slug, null, sourceId, null, null, source);
            }
            if (sameContent(source, target)) {
                return null; // created identically on both sides: already converged (linked on merge)
            }
            GitlessFieldMerge.Result merge = GitlessFieldMerge.merge(null, source, target);
            return new GitlessEntityDiff(type, GitlessDiffAction.CONFLICT, slug, targetId, sourceId, null, target, source,
                    merge.merged(), merge.conflicts());
        }
        Side sourceSide = side(source, base);
        Side targetSide = side(target, base);
        GitlessDiffAction action = decide(sourceSide, targetSide, source, target);
        if (action == null) {
            return null;
        }
        if (action == GitlessDiffAction.CONFLICT && sourceSide == Side.CHANGED && targetSide == Side.CHANGED) {
            // Both sides edited it: only the SAME field (or relation entry) changed differently conflicts.
            GitlessFieldMerge.Result merge = GitlessFieldMerge.merge(base, source, target);
            if (merge.clean()) {
                if (sameContent(merge.merged(), target)) {
                    return null; // the target already holds everything the source changed
                }
                return new GitlessEntityDiff(type, GitlessDiffAction.MODIFIED, slug, targetId, sourceId, base, target, source,
                        merge.merged());
            }
            return new GitlessEntityDiff(type, GitlessDiffAction.CONFLICT, slug, targetId, sourceId, base, target, source,
                    merge.merged(), merge.conflicts());
        }
        List<GitlessFieldMerge.FieldConflict> conflicts = action == GitlessDiffAction.CONFLICT
                ? List.of(wholeEntityConflict(base, source, target)) : List.of();
        return new GitlessEntityDiff(type, action, slug, targetId, sourceId, base, target, source, null, conflicts);
    }

    public static String describe(GitlessEntityDiff diff) {
        return diff.typeLabel() + "/" + diff.slug() + " (" + diff.action() + ")";
    }

    /** The merge-base documents of the pair, by path. */
    public Map<String, JsonNode> bases(ForkRelationship rel) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        mergeBases.findByChildEnvironmentIdAndParentEnvironmentId(rel.childEnvironmentId(), rel.parentEnvironmentId())
                .forEach(b -> out.put(b.getPath(), b.getContent()));
        return out;
    }

    /**
     * Moves the merge base forward after a merge was applied (the gitless equivalent of the merge
     * commit becoming the new merge-base), per path:
     * <ul>
     *   <li>the source has it → the source's document is the new base (the target now holds every
     *       source change, or the merge would have stopped on a conflict; a target-only change stays
     *       visible to a later reverse merge). This also covers a target deletion the merge kept: the
     *       deletion stands until the source changes the definition again;</li>
     *   <li>the source does not have it → no base (both gone, or the target kept its own version of
     *       something the source deleted: from now on it is the target's own definition).</li>
     * </ul>
     */
    public void advanceMergeBase(ForkRelationship rel) {
        Map<String, DefinitionDocuments.Definition> source = repositories.definitions(rel.sourceEnvironmentId());
        Map<String, DefinitionDocuments.Definition> target = repositories.definitions(rel.targetEnvironmentId());
        Map<String, EnvironmentMergeBaseEntity> existing = new LinkedHashMap<>();
        mergeBases.findByChildEnvironmentIdAndParentEnvironmentId(rel.childEnvironmentId(), rel.parentEnvironmentId())
                .forEach(b -> existing.put(b.getPath(), b));
        Instant now = Instant.now();
        TreeSet<String> paths = new TreeSet<>(existing.keySet());
        paths.addAll(source.keySet());
        paths.addAll(target.keySet());
        for (String path : paths) {
            DefinitionDocuments.Definition s = source.get(path);
            EnvironmentMergeBaseEntity row = existing.get(path);
            boolean linked = row != null || target.containsKey(path);
            if (s == null || !linked) {
                // Source lacks it (dropped), or a target-less source definition nothing merged (no base yet).
                if (row != null) {
                    mergeBases.delete(row);
                }
                continue;
            }
            if (row != null && sameContent(row.getContent(), s.document())) {
                continue;
            }
            if (row == null) {
                row = EnvironmentMergeBaseEntity.builder().childEnvironmentId(rel.childEnvironmentId())
                        .parentEnvironmentId(rel.parentEnvironmentId()).path(path).build();
            }
            row.setContent(s.document());
            row.setUpdatedAt(now);
            mergeBases.save(row);
        }
    }

    private enum Side { UNCHANGED, CHANGED, DELETED }

    private static Side side(JsonNode content, JsonNode base) {
        if (content == null) {
            return Side.DELETED;
        }
        return sameContent(content, base) ? Side.UNCHANGED : Side.CHANGED;
    }

    private static GitlessDiffAction decide(Side sourceSide, Side targetSide, JsonNode source, JsonNode target) {
        if (sourceSide == Side.UNCHANGED) {
            return null;
        }
        if (sourceSide == Side.CHANGED) {
            return switch (targetSide) {
                case UNCHANGED -> GitlessDiffAction.MODIFIED;
                case CHANGED -> sameContent(source, target) ? null : GitlessDiffAction.CONFLICT;
                case DELETED -> GitlessDiffAction.CONFLICT;
            };
        }
        return switch (targetSide) {
            case UNCHANGED -> GitlessDiffAction.DELETED;
            case CHANGED -> GitlessDiffAction.CONFLICT;
            case DELETED -> null;
        };
    }

    /** Key-order-independent content equality (jsonb does not keep key order). */
    public static boolean sameContent(JsonNode a, JsonNode b) {
        return ContentHashes.same(a, b);
    }

    private static GitlessFieldMerge.FieldConflict wholeEntityConflict(JsonNode base, JsonNode source, JsonNode target) {
        JsonNode missing = MissingNode.getInstance();
        return new GitlessFieldMerge.FieldConflict(GitlessFieldMerge.WHOLE_ENTITY, GitlessFieldMerge.WHOLE_ENTITY, null,
                base == null ? missing : base, source == null ? missing : source, target == null ? missing : target);
    }

    private static ObjectNode document(DefinitionDocuments.Definition definition) {
        return definition == null ? null : definition.document();
    }
}
