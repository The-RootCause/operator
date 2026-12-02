package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.merge.MergePreviewEntry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link GitlessPreviewMapper#changes}: what each field / relation-entry change does. */
class GitlessPreviewMapperTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void aGrantAddedWithNoOverridesIsAnAddedChangeNotNullToNull() {
        ObjectNode before = mapper.createObjectNode().put("slug", "oracle");
        ObjectNode after = mapper.createObjectNode().put("slug", "oracle");
        after.putObject("tools").putNull("qa-weather");

        List<MergePreviewEntry.FieldChange> changes = GitlessPreviewMapper.changes(before, after);

        assertEquals(1, changes.size());
        MergePreviewEntry.FieldChange grant = changes.get(0);
        assertEquals("tools/qa-weather", grant.path());
        assertTrue(grant.before().isNull());
        assertTrue(grant.after().isNull());
        assertEquals(MergePreviewEntry.FieldChange.ADDED, grant.change());
    }

    @Test
    void removedAndChangedEntriesAndTopLevelFieldsAreLabelled() {
        ObjectNode before = mapper.createObjectNode().put("slug", "oracle").put("description", "old");
        before.putObject("tools").putNull("gone");
        before.with("tools").putObject("kept").put("limit", 1);
        ObjectNode after = mapper.createObjectNode().put("slug", "oracle").put("description", "new").put("instructionsText", "hi");
        after.putObject("tools").putObject("kept").put("limit", 2);

        List<MergePreviewEntry.FieldChange> changes = GitlessPreviewMapper.changes(before, after);

        assertEquals(MergePreviewEntry.FieldChange.CHANGED, byPath(changes, "description").change());
        assertEquals(MergePreviewEntry.FieldChange.ADDED, byPath(changes, "instructionsText").change());
        assertEquals(MergePreviewEntry.FieldChange.REMOVED, byPath(changes, "tools/gone").change());
        assertEquals(MergePreviewEntry.FieldChange.CHANGED, byPath(changes, "tools/kept").change());
    }

    private static MergePreviewEntry.FieldChange byPath(List<MergePreviewEntry.FieldChange> changes, String path) {
        return changes.stream().filter(c -> c.path().equals(path)).findFirst().orElseThrow();
    }
}
