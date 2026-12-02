package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.persistence.jpa.entity.SyncConflictEntity;
import com.platform.persistence.jpa.entity.SyncConflictKind;
import com.platform.persistence.jpa.repository.SyncConflictRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@link GitlessConflictService}: persisted conflict lifecycle and resolution rules. */
class GitlessConflictServiceTest {

    private static final UUID SOURCE = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<SyncConflictEntity> rows = new ArrayList<>();
    private GitlessConflictService service;

    @BeforeEach
    void setUp() {
        SyncConflictRepository repository = mock(SyncConflictRepository.class);
        when(repository.findByEnvironmentIdAndTargetEnvironmentId(SOURCE, TARGET)).thenAnswer(inv -> List.copyOf(rows));
        when(repository.save(any(SyncConflictEntity.class))).thenAnswer(inv -> {
            SyncConflictEntity row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId(UUID.randomUUID());
                rows.add(row);
            }
            return row;
        });
        service = new GitlessConflictService(repository, mapper);
    }

    private ObjectNode agent(String name, String description) {
        ObjectNode node = mapper.createObjectNode().put("slug", "oracle").put("name", name).put("description", description);
        node.putNull("instructionsText");
        return node;
    }

    private GitlessEntityDiff fieldConflict(UUID targetId, ObjectNode base, ObjectNode source, ObjectNode target) {
        GitlessFieldMerge.Result merge = GitlessFieldMerge.merge(base, source, target);
        return new GitlessEntityDiff("AGENT", GitlessDiffAction.CONFLICT, "oracle", targetId, UUID.randomUUID(),
                base, target, source, merge.merged(), merge.conflicts());
    }

    @Test
    void recordOpensOneRowPerConflictWithFieldDetail() {
        UUID targetId = UUID.randomUUID();
        service.record(SOURCE, TARGET, List.of(fieldConflict(targetId, agent("Oracle", "base"), agent("Oracle", "child"), agent("Oracle", "parent"))), null);

        assertEquals(1, rows.size());
        SyncConflictEntity row = rows.get(0);
        assertEquals(SyncConflictKind.GITLESS_MERGE_CONFLICT, row.getKind());
        assertEquals("OPEN", row.getStatus());
        assertEquals("agent", row.getEntityType());
        assertEquals(targetId, row.getEntityId());
        assertEquals("FIELDS", row.getDetails().get("conflictKind").asText());
        ObjectNode field = (ObjectNode) row.getDetails().get("fields").get(0);
        assertEquals("description", field.get("path").asText());
        assertEquals("base", field.get("base").asText());
        assertEquals("child", field.get("source").asText());
        assertEquals("parent", field.get("target").asText());
        assertTrue(field.get("customAllowed").asBoolean());
    }

    @Test
    void recordingTheSameConflictAgainKeepsItsRowAndAVanishedOneBecomesObsolete() {
        UUID targetId = UUID.randomUUID();
        GitlessEntityDiff conflict = fieldConflict(targetId, agent("Oracle", "base"), agent("Oracle", "child"), agent("Oracle", "parent"));
        service.record(SOURCE, TARGET, List.of(conflict), null);
        service.record(SOURCE, TARGET, List.of(conflict), null);
        assertEquals(1, rows.size());

        service.record(SOURCE, TARGET, List.of(), null); // the two sides were aligned by hand
        assertEquals("OBSOLETE", rows.get(0).getStatus());
    }

    @Test
    void resolveWithFieldsRequiresAChoiceForEveryConflictingPath() {
        UUID targetId = UUID.randomUUID();
        service.record(SOURCE, TARGET, List.of(fieldConflict(targetId, agent("Oracle", "base"), agent("Oracle (c)", "child"), agent("Oracle (p)", "parent"))), null);
        SyncConflictEntity row = rows.get(0);

        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class, () -> service.resolve(row, "fields",
                List.of(new GitlessConflictService.FieldChoice("description", "SOURCE", null)), "dev"));
        assertTrue(missing.getMessage().contains("name"));

        service.resolve(row, "fields", List.of(
                new GitlessConflictService.FieldChoice("description", "CUSTOM", TextNode.valueOf("agreed")),
                new GitlessConflictService.FieldChoice("name", "TARGET", null)), "dev");
        assertEquals("RESOLVED", row.getStatus());
        assertEquals("fields", row.getResolutionStrategy());
        assertEquals("agreed", row.getDetails().at("/resolution/fields/description/value").asText());
    }

    @Test
    void resolveRejectsAnEditedSlugAndTheGitSyncManualStrategy() {
        UUID targetId = UUID.randomUUID();
        ObjectNode base = agent("Oracle", "d");
        ObjectNode source = agent("Oracle", "d").put("kind", "A");
        ObjectNode target = agent("Oracle", "d").put("kind", "B");
        service.record(SOURCE, TARGET, List.of(fieldConflict(targetId, base, source, target)), null);
        SyncConflictEntity row = rows.get(0);

        assertThrows(IllegalArgumentException.class, () -> service.resolve(row, "fields",
                List.of(new GitlessConflictService.FieldChoice("kind", "CUSTOM", TextNode.valueOf("x"))), "dev"));
        assertThrows(IllegalArgumentException.class, () -> service.resolve(row, "manual", List.of(), "dev"));
    }

    @Test
    void theTargetsMainAgentCanOnlyBeKept() {
        UUID mainAgentId = UUID.randomUUID();
        ObjectNode base = agent("Oracle", "d");
        GitlessEntityDiff deletesMain = new GitlessEntityDiff("AGENT", GitlessDiffAction.CONFLICT, "oracle",
                mainAgentId, UUID.randomUUID(), base, base, null, null,
                List.of(new GitlessFieldMerge.FieldConflict(GitlessFieldMerge.WHOLE_ENTITY, GitlessFieldMerge.WHOLE_ENTITY, null,
                        base, MissingNode.getInstance(), base)));
        service.record(SOURCE, TARGET, List.of(deletesMain), mainAgentId);
        SyncConflictEntity row = rows.get(0);

        assertFalse(row.getDetails().get("keepSourceAllowed").asBoolean());
        assertThrows(IllegalArgumentException.class, () -> service.resolve(row, "keep-source", List.of(), "dev"));
        service.resolve(row, "keep-target", List.of(), "dev");
        assertEquals("RESOLVED", row.getStatus());
    }

    @Test
    void keepingTheSourceOfATargetDeletedConflictRecreatesTheEntity() {
        ObjectNode source = agent("Helper v2", "d");
        GitlessEntityDiff targetDeleted = new GitlessEntityDiff("AGENT", GitlessDiffAction.CONFLICT, "helper",
                UUID.randomUUID(), UUID.randomUUID(), agent("Helper", "d"), null, source, null, List.of());

        GitlessEntityDiff resolved = service.resolvedEntry(targetDeleted,
                mapper.createObjectNode().set("fields", mapper.createObjectNode().set("*", mapper.createObjectNode().put("choice", "SOURCE"))));

        assertEquals(GitlessDiffAction.ADDED, resolved.action());
        assertNull(resolved.targetEntityId());
        assertNull(service.resolvedEntry(targetDeleted,
                mapper.createObjectNode().set("fields", mapper.createObjectNode().set("*", mapper.createObjectNode().put("choice", "TARGET")))));
    }

    @Test
    void keepingTheTargetForEveryConflictingFieldOfAnOtherwiseUnchangedEntityIsNoChangeAtAll() {
        // The preview counted such an entity as "Updates 1 agent" although the merge leaves it alone.
        ObjectNode base = agent("Oracle", "base");
        ObjectNode source = agent("Oracle", "child");
        ObjectNode target = agent("Oracle", "parent");
        GitlessEntityDiff conflict = fieldConflict(UUID.randomUUID(), base, source, target);
        ObjectNode keepTarget = mapper.createObjectNode();
        keepTarget.putObject("fields").putObject("description").put("choice", "TARGET");

        assertNull(service.resolvedEntry(conflict, keepTarget));

        // Keeping the target's value while another field still merges in is a real change.
        ObjectNode sourceWithInstructions = agent("Oracle", "child").put("instructionsText", "new instructions");
        GitlessEntityDiff mixed = fieldConflict(UUID.randomUUID(), base, sourceWithInstructions, target);
        GitlessEntityDiff resolved = service.resolvedEntry(mixed, keepTarget);
        assertEquals(GitlessDiffAction.MODIFIED, resolved.action());
        assertEquals("parent", resolved.mergedContent().get("description").asText());
        assertEquals("new instructions", resolved.mergedContent().get("instructionsText").asText());
    }
}
