package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.platform.application.merge.MergePreviewEntry;
import com.platform.persistence.jpa.entity.SyncConflictEntity;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Turns a gitless diff into {@link MergePreviewEntry} rows: for every entity, the field-level
 * difference between the target as it is now and the content the merge will write (the merged
 * content for a field-level merge, not the source's) — so the preview states the real merge result
 * and shows relation changes (tool grants, KB links, subagent edges, KB sources).
 */
public final class GitlessPreviewMapper {

    private GitlessPreviewMapper() {
    }

    public static List<MergePreviewEntry> entries(GitlessDiffResult diff, List<SyncConflictEntity> appliedResolutions) {
        List<MergePreviewEntry> out = new ArrayList<>();
        for (GitlessEntityDiff e : diff.entries()) {
            boolean resolved = appliedResolutions.stream().anyMatch(row ->
                    GitlessConflictService.entityTypeColumn(e.entityType()).equals(row.getEntityType())
                            && Objects.equals(row.getEntityId(), e.targetEntityId()));
            if (e.action() == GitlessDiffAction.CONFLICT) {
                List<MergePreviewEntry.FieldConflict> conflicts = e.conflicts().stream()
                        .map(c -> new MergePreviewEntry.FieldConflict(c.path(), c.field(), c.key(), wire(c.base()), wire(c.source()), wire(c.target())))
                        .toList();
                out.add(new MergePreviewEntry(e.typeLabel(), e.slug(), e.action().name(), false, List.of(), conflicts));
                continue;
            }
            JsonNode after = switch (e.action()) {
                case DELETED -> null;
                case ADDED -> e.sourceContent();
                default -> e.mergedContent() != null ? e.mergedContent() : e.sourceContent();
            };
            JsonNode before = e.action() == GitlessDiffAction.ADDED ? null : e.targetContent();
            out.add(new MergePreviewEntry(e.typeLabel(), e.slug(), e.action().name(), resolved, changes(before, after), List.of()));
        }
        return out;
    }

    /** Field-by-field (relation fields: entry-by-entry) differences between two contents. */
    public static List<MergePreviewEntry.FieldChange> changes(JsonNode before, JsonNode after) {
        List<MergePreviewEntry.FieldChange> out = new ArrayList<>();
        for (String field : keys(before, after)) {
            JsonNode b = path(before, field);
            JsonNode a = path(after, field);
            if (same(a, b)) {
                continue;
            }
            boolean relation = GitlessFieldMerge.RELATION_FIELDS.contains(field)
                    && (b.isNull() || b.isObject()) && (a.isNull() || a.isObject());
            if (!relation) {
                out.add(new MergePreviewEntry.FieldChange(field, field, null, b, a,
                        b.isNull() ? MergePreviewEntry.FieldChange.ADDED
                                : a.isNull() ? MergePreviewEntry.FieldChange.REMOVED : MergePreviewEntry.FieldChange.CHANGED));
                continue;
            }
            for (String key : keys(b.isObject() ? b : null, a.isObject() ? a : null)) {
                JsonNode be = path(b, key);
                JsonNode ae = path(a, key);
                // A relation entry's JSON null is a real value (e.g. a grant with no overrides), so
                // presence matters: an entry added/removed with a null value is still a change.
                boolean presenceChanged = b.has(key) != a.has(key);
                if (presenceChanged || !same(ae, be)) {
                    boolean wasPresent = b.has(key);
                    boolean isPresent = a.has(key);
                    String change = !wasPresent ? MergePreviewEntry.FieldChange.ADDED
                            : !isPresent ? MergePreviewEntry.FieldChange.REMOVED : MergePreviewEntry.FieldChange.CHANGED;
                    out.add(new MergePreviewEntry.FieldChange(field + "/" + key, field, key, be, ae, change));
                }
            }
        }
        return out;
    }

    private static JsonNode path(JsonNode node, String key) {
        if (node == null) {
            return NullNode.instance;
        }
        return wire(node.path(key));
    }

    private static JsonNode wire(JsonNode node) {
        return node == null || node.isMissingNode() ? NullNode.instance : node;
    }

    private static boolean same(JsonNode a, JsonNode b) {
        return Objects.equals(ContentHashes.canonicalHash(a), ContentHashes.canonicalHash(b));
    }

    private static Set<String> keys(JsonNode before, JsonNode after) {
        Set<String> keys = new LinkedHashSet<>();
        if (before != null && before.isObject()) {
            before.fieldNames().forEachRemaining(keys::add);
        }
        if (after != null && after.isObject()) {
            after.fieldNames().forEachRemaining(keys::add);
        }
        return keys;
    }
}
