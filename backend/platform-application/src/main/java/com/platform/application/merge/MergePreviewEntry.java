package com.platform.application.merge;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * One entity of a gitless merge preview, with what the merge will actually do to it (the
 * preview used to be a client-composed whole-entity target-vs-source diff, which misstated a
 * field-level merge — it showed the target's own, kept description as about to be overwritten).
 *
 * @param entityType  {@code agent} / {@code tool} / {@code knowledge_base}
 * @param action      {@code ADDED} / {@code MODIFIED} / {@code DELETED} / {@code CONFLICT}
 * @param resolved    a stored conflict resolution produced this entry (it was a conflict)
 * @param changes     target-now → target-after-merge, one per changed field or relation entry
 *                    (path {@code field} or {@code field/key}, e.g. {@code toolGrants/weather})
 * @param conflicts   only for {@code CONFLICT}: the conflicting fields with base/source/target values
 */
public record MergePreviewEntry(
        String entityType,
        String slug,
        String action,
        boolean resolved,
        List<FieldChange> changes,
        List<FieldConflict> conflicts) {

    /**
     * {@code before}/{@code after} are JSON null when the field or entry is absent on that side, so
     * {@code change} says what actually happens (a newly granted tool with no overrides used to
     * read "not set → not set"): {@code ADDED} (absent before), {@code REMOVED} (absent after) or
     * {@code CHANGED}.
     */
    public record FieldChange(String path, String field, String key, JsonNode before, JsonNode after, String change) {

        public static final String ADDED = "ADDED";
        public static final String REMOVED = "REMOVED";
        public static final String CHANGED = "CHANGED";
    }

    public record FieldConflict(String path, String field, String key, JsonNode base, JsonNode source, JsonNode target) {
    }
}
