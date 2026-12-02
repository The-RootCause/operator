package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link GitlessFieldMerge}: per-field and per-relation-entry 3-way merge, and resolution. */
class GitlessFieldMergeTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode agent(String description) {
        ObjectNode node = mapper.createObjectNode().put("slug", "oracle").put("description", description);
        node.putObject("tools").putNull("lookup-order");
        return node;
    }

    @Test
    void grantsAddedOnEachSideMergeAsAUnion() {
        ObjectNode base = agent("d");
        ObjectNode source = agent("d");
        ((ObjectNode) source.get("tools")).putNull("qa-weather");
        ObjectNode target = agent("d");
        ((ObjectNode) target.get("tools")).putNull("refunds");

        GitlessFieldMerge.Result result = GitlessFieldMerge.merge(base, source, target);

        assertTrue(result.clean());
        assertEquals(List.of("lookup-order", "qa-weather", "refunds"),
                iterate(result.merged().get("tools")));
    }

    @Test
    void aGrantRemovedOnOneSideAndUntouchedOnTheOtherIsRemoved() {
        ObjectNode base = agent("d");
        ObjectNode source = agent("d");
        source.remove("tools");
        ObjectNode target = agent("d");

        GitlessFieldMerge.Result result = GitlessFieldMerge.merge(base, source, target);

        assertTrue(result.clean());
        assertFalse(result.merged().has("tools"), "an emptied relation stays absent, like the content builder emits it");
    }

    @Test
    void theSameGrantChangedDifferentlyIsAnEntryLevelConflict() {
        ObjectNode base = agent("d");
        ObjectNode source = agent("d");
        ((ObjectNode) source.get("tools")).putObject("lookup-order").put("descriptionOverride", "a");
        ObjectNode target = agent("d");
        ((ObjectNode) target.get("tools")).putObject("lookup-order").put("descriptionOverride", "b");

        GitlessFieldMerge.Result result = GitlessFieldMerge.merge(base, source, target);

        assertEquals(1, result.conflicts().size());
        GitlessFieldMerge.FieldConflict conflict = result.conflicts().get(0);
        assertEquals("tools/lookup-order", conflict.path());
        assertEquals("tools", conflict.field());
        assertEquals("lookup-order", conflict.key());
    }

    @Test
    void withNoBaseEveryDifferingFieldConflicts() {
        GitlessFieldMerge.Result result = GitlessFieldMerge.merge(null, agent("mine"), agent("theirs"));

        assertEquals(List.of("description"), result.conflicts().stream().map(GitlessFieldMerge.FieldConflict::path).toList());
    }

    @Test
    void resolveAppliesTheChosenValuesAndKeepsNonConflictingMerges() {
        ObjectNode base = agent("base");
        ObjectNode source = agent("source").put("instructionsText", "new");
        ObjectNode target = agent("target");
        GitlessFieldMerge.Result result = GitlessFieldMerge.merge(base, source, target);

        ObjectNode resolved = GitlessFieldMerge.resolve(result, Map.of("description", TextNode.valueOf("agreed")));

        assertEquals("agreed", resolved.get("description").asText());
        assertEquals("new", resolved.get("instructionsText").asText());
    }

    @Test
    void resolvingARelationEntryToAbsentRemovesIt() {
        ObjectNode base = agent("d");
        ObjectNode source = agent("d");
        ((ObjectNode) source.get("tools")).putObject("lookup-order").put("x", 1);
        ObjectNode target = agent("d");
        ((ObjectNode) target.get("tools")).putObject("lookup-order").put("x", 2);
        GitlessFieldMerge.Result result = GitlessFieldMerge.merge(base, source, target);

        ObjectNode resolved = GitlessFieldMerge.resolve(result, Map.of("tools/lookup-order", MissingNode.getInstance()));

        assertFalse(resolved.has("tools"));
    }

    @Test
    void valueAtReadsFieldsAndRelationEntries() {
        ObjectNode content = agent("d");
        assertEquals("d", GitlessFieldMerge.valueAt(content, "description").asText());
        assertTrue(GitlessFieldMerge.valueAt(content, "tools/lookup-order").isNull());
        assertTrue(GitlessFieldMerge.valueAt(content, "tools/none").isMissingNode());
    }

    private static List<String> iterate(com.fasterxml.jackson.databind.JsonNode node) {
        List<String> names = new java.util.ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        java.util.Collections.sort(names);
        return names;
    }
}
