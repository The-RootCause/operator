package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Field-level 3-way merge of two entity contents against their merge base, extended with
 * per-entry merging of the relation fields and conflict detail for the resolve flow.
 *
 * <p>Per top-level field: equal sides, or only the source changed it → source's value; only the
 * target changed it → target's value; both changed it differently → a {@link FieldConflict}. The
 * relation fields ({@link #RELATION_FIELDS} — an agent's tools, knowledge bases and subagents, a
 * KB's sources, a skill's references, declared variables: each an object keyed by slug / key) are merged one entry at a
 * time with the same rule, so granting tool A on one side and tool B on the other is not a
 * conflict; only the SAME entry changed differently is (path {@code "<field>/<key>"}).
 *
 * <p>With no base at all ({@code base == null}: the same slug created independently on both sides)
 * nothing can be attributed to one side, so every differing field / relation entry is a conflict.
 *
 * <p>Absent stays absent: a chosen side's missing field is left out of the merged object (content
 * omits unset optional fields, so the merged object hashes exactly like the entity it becomes).
 */
public final class GitlessFieldMerge {

    /** Path of the single pseudo-field of a delete-vs-modify conflict: the whole entity. */
    public static final String WHOLE_ENTITY = "*";

    /**
     * Canonical-document fields merged one entry at a time (objects keyed by slug / source key /
     * reference name / variable key) rather than as one opaque value.
     */
    public static final Set<String> RELATION_FIELDS =
            Set.of("tools", "knowledge_bases", "subagents", "sources", "references", "variables");

    private GitlessFieldMerge() {
    }

    /**
     * One conflicting field (or relation entry). {@code key} is null for a top-level field;
     * {@code path} is {@code field} or {@code field/key}. Values are {@link MissingNode} when the
     * field/entry is absent on that side.
     */
    public record FieldConflict(String path, String field, String key, JsonNode base, JsonNode source, JsonNode target) {
    }

    /** {@code merged} holds every non-conflicting field merged, and the TARGET's value for each conflict. */
    public record Result(ObjectNode merged, List<FieldConflict> conflicts) {
        public boolean clean() {
            return conflicts.isEmpty();
        }
    }

    public static Result merge(JsonNode base, JsonNode source, JsonNode target) {
        if (source == null || target == null || !source.isObject() || !target.isObject()
                || (base != null && !base.isObject())) {
            throw new IllegalArgumentException("field merge needs object contents on both sides");
        }
        boolean noBase = base == null;
        ObjectNode merged = JsonNodeFactory.instance.objectNode();
        List<FieldConflict> conflicts = new ArrayList<>();
        for (String field : keys(base, source, target)) {
            JsonNode b = noBase ? MissingNode.getInstance() : base.path(field);
            JsonNode s = source.path(field);
            JsonNode t = target.path(field);
            Choice choice = choose(noBase, b, s, t);
            if (choice != Choice.CONFLICT) {
                putIfPresent(merged, field, choice == Choice.SOURCE ? s : t);
                continue;
            }
            if (RELATION_FIELDS.contains(field) && objectOrAbsent(b) && objectOrAbsent(s) && objectOrAbsent(t)) {
                ObjectNode entries = JsonNodeFactory.instance.objectNode();
                for (String key : keys(b.isObject() ? b : null, s.isObject() ? s : null, t.isObject() ? t : null)) {
                    JsonNode be = b.path(key);
                    JsonNode se = s.path(key);
                    JsonNode te = t.path(key);
                    Choice entryChoice = chooseEntry(noBase, be, se, te);
                    if (entryChoice == Choice.CONFLICT) {
                        conflicts.add(new FieldConflict(field + "/" + key, field, key, be, se, te));
                        putIfPresent(entries, key, te);
                    } else {
                        putIfPresent(entries, key, entryChoice == Choice.SOURCE ? se : te);
                    }
                }
                // An empty map is still a declaration ("no tools"), unlike an absent field.
                if (!entries.isEmpty() || s.isObject() || t.isObject()) {
                    merged.set(field, entries);
                }
                continue;
            }
            conflicts.add(new FieldConflict(field, field, null, b, s, t));
            putIfPresent(merged, field, t);
        }
        return new Result(merged, conflicts);
    }

    /**
     * {@code result.merged()} with every conflict replaced by the chosen value for its path
     * ({@link MissingNode} = leave the field / entry out). A conflict with no chosen value keeps the
     * target's value.
     */
    public static ObjectNode resolve(Result result, Map<String, JsonNode> chosen) {
        ObjectNode merged = result.merged().deepCopy();
        for (FieldConflict conflict : result.conflicts()) {
            if (!chosen.containsKey(conflict.path())) {
                continue;
            }
            JsonNode value = chosen.get(conflict.path());
            boolean absent = value == null || value.isMissingNode();
            if (conflict.key() == null) {
                if (absent) {
                    merged.remove(conflict.field());
                } else {
                    merged.set(conflict.field(), value);
                }
                continue;
            }
            JsonNode existing = merged.get(conflict.field());
            ObjectNode entries = existing instanceof ObjectNode o ? o : JsonNodeFactory.instance.objectNode();
            if (absent) {
                entries.remove(conflict.key());
            } else {
                entries.set(conflict.key(), value);
            }
            if (entries.isEmpty()) {
                merged.remove(conflict.field());
            } else {
                merged.set(conflict.field(), entries);
            }
        }
        return merged;
    }

    /** The value at {@code field} or {@code field/key} in {@code content}; {@link MissingNode} if absent. */
    public static JsonNode valueAt(JsonNode content, String path) {
        if (content == null) {
            return MissingNode.getInstance();
        }
        int slash = path.indexOf('/');
        if (slash < 0) {
            return content.path(path);
        }
        return content.path(path.substring(0, slash)).path(path.substring(slash + 1));
    }

    private enum Choice { SOURCE, TARGET, CONFLICT }

    private static Choice choose(boolean noBase, JsonNode b, JsonNode s, JsonNode t) {
        if (same(s, t)) {
            return Choice.SOURCE;
        }
        if (noBase) {
            return Choice.CONFLICT;
        }
        if (same(t, b)) {
            return Choice.SOURCE;
        }
        if (same(s, b)) {
            return Choice.TARGET;
        }
        return Choice.CONFLICT;
    }

    /**
     * {@link #choose} for one relation entry. Unlike a top-level field, an entry's JSON null is a
     * real value (e.g. a tool grant with no overrides), so absent and null must NOT compare equal
     * here — otherwise an entry added only on the target (source absent, target null) would be
     * attributed to the source and dropped.
     */
    private static Choice chooseEntry(boolean noBase, JsonNode b, JsonNode s, JsonNode t) {
        if (s.equals(t)) {
            return Choice.SOURCE;
        }
        if (noBase) {
            return Choice.CONFLICT;
        }
        if (t.equals(b)) {
            return Choice.SOURCE;
        }
        if (s.equals(b)) {
            return Choice.TARGET;
        }
        return Choice.CONFLICT;
    }

    /** Absent and JSON null compare equal (an unset optional field is either, depending on the builder). */
    private static boolean same(JsonNode a, JsonNode b) {
        return normalize(a).equals(normalize(b));
    }

    private static JsonNode normalize(JsonNode node) {
        return node == null || node.isMissingNode() ? NullNode.instance : node;
    }

    private static boolean objectOrAbsent(JsonNode node) {
        return node.isMissingNode() || node.isNull() || node.isObject();
    }

    private static void putIfPresent(ObjectNode out, String key, JsonNode value) {
        if (!value.isMissingNode()) {
            out.set(key, value);
        }
    }

    private static Set<String> keys(JsonNode base, JsonNode source, JsonNode target) {
        Set<String> keys = new LinkedHashSet<>();
        if (target != null) {
            target.fieldNames().forEachRemaining(keys::add);
        }
        if (source != null) {
            source.fieldNames().forEachRemaining(keys::add);
        }
        if (base != null) {
            base.fieldNames().forEachRemaining(keys::add);
        }
        return keys;
    }
}
