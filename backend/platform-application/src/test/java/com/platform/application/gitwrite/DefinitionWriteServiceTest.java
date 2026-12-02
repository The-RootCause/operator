package com.platform.application.gitwrite;

import com.platform.domain.SyncStatus;
import com.platform.domain.ToolKind;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.write.GitWriteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.platform.application.gitwrite.GitWriteFixture.ENV_ID;
import static com.platform.application.gitwrite.GitWriteFixture.GITLESS_ENV_ID;
import static com.platform.application.gitwrite.GitWriteFixture.ORG_ID;
import static com.platform.application.gitwrite.GitWriteFixture.PROJECT_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The shared write path: placeholder rollback, the pending marker, the protected gate, audit, stale bases. */
class DefinitionWriteServiceTest {

    private GitWriteFixture f;
    private DefinitionWriteService writes;
    private ToolRepository tools;
    private ToolEntity tool;
    private DefinitionRow row;

    @BeforeEach
    void setUp() {
        f = new GitWriteFixture();
        writes = f.writes;
        tools = mock(ToolRepository.class);
        tool = ToolEntity.builder().id(UUID.randomUUID()).environmentId(ENV_ID).slug("lookup").filePath("tools/lookup/tool.yaml")
                .kind(ToolKind.HTTP).sourceBlobSha("blob-1").syncStatus(SyncStatus.DIRTY).updatedAt(Instant.now()).build();
        row = DefinitionRow.of(tool, tools);
    }

    private ChangeProposalResult create(UUID environmentId) {
        return writes.create(writes.target(environmentId), row, tool.getFilePath(), "id: x\n", "Create tool lookup", "user-1",
                "tool", tool.getId());
    }

    @Test
    void create_directCommit_anchorsThePlaceholderAndAuditsTheCommit() {
        when(f.gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c1", "b1"));

        ChangeProposalResult result = create(ENV_ID);

        assertEquals(new ChangeProposalResult.DirectCommit("c1", "b1"), result);
        assertEquals("c1", tool.getSourceCommitSha());
        assertEquals("b1", tool.getSourceBlobSha());
        assertEquals(SyncStatus.CLEAN, tool.getSyncStatus());
        verify(tools).save(tool);
        verify(tools, never()).deleteById(any());
        ArgumentCaptor<GitWriteService.ProposeChangeCommand> command = ArgumentCaptor.forClass(GitWriteService.ProposeChangeCommand.class);
        verify(f.gitWriteService).proposeChange(command.capture());
        assertNull(command.getValue().baseBlobSha(), "a create writes a file that must not exist yet");
        verify(f.auditService).record(eq(ActorType.USER), eq("user-1"), eq("tool.change.committed"), eq("tool"), eq(tool.getId()),
                isNull(), any(), eq("c1"), any(), eq(ORG_ID), eq(PROJECT_ID), eq(ENV_ID));
    }

    @Test
    void create_pullRequest_keepsThePlaceholderMarkedPending() {
        when(f.gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.PullRequestResult(3, "https://git.example.test/pr/3", "b"));

        assertTrue(create(ENV_ID) instanceof ChangeProposalResult.PullRequest);

        assertEquals(SyncStatus.DIRTY, tool.getSyncStatus());
        assertEquals("https://git.example.test/pr/3", tool.getPendingPrUrl());
        assertNull(tool.getSourceCommitSha(), "not anchored to a commit the served branch doesn't have");
        assertEquals("blob-1", tool.getSourceBlobSha());
        verify(tools).save(tool);
        verify(tools, never()).deleteById(any());
    }

    @Test
    void create_staleBase_deletesThePlaceholderAndReportsTheConflict() {
        when(f.gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.StaleBaseResult("other", null));

        assertTrue(create(ENV_ID) instanceof ChangeProposalResult.StaleBase);

        verify(tools).deleteById(tool.getId());
        verify(tools, never()).save(any());
        verify(f.conflictNotificationPort).notifyConflict(any());
    }

    @Test
    void create_thrownWriteFailure_deletesThePlaceholderAndRethrows() {
        IllegalStateException failure = new IllegalStateException("host unreachable");
        when(f.gitWriteService.proposeChange(any())).thenThrow(failure);

        assertSame(failure, assertThrows(IllegalStateException.class, () -> create(ENV_ID)));

        verify(tools).deleteById(tool.getId());
        verify(tools, never()).save(any());
    }

    @Test
    void create_protectedGitlessEnvironment_isRefusedBeforeWritingAndDeletesThePlaceholder() {
        f.stubGitlessEnvironmentAndProject();
        EnvironmentEntity environment = f.environmentRepository.findById(GITLESS_ENV_ID).orElseThrow();
        environment.setProtected(true);

        assertThrows(ProtectedEnvironmentException.class, () -> create(GITLESS_ENV_ID));

        verifyNoInteractions(f.gitWriteService);
        verify(tools).deleteById(tool.getId());
    }

    @Test
    void write_protectedGitEnvironment_isProposedAsAPullRequest() {
        f.protectEnvironment();

        ChangeProposalResult result = writes.write(writes.target(ENV_ID), tool.getFilePath(), "id: x\n", "blob-1",
                "Update tool lookup", "user-1", "tool", tool.getId(), null);

        assertEquals(new ChangeProposalResult.PullRequest(9, "https://git.example.test/pr/9", "platform/x"), result);
        ArgumentCaptor<GitWriteService.ProposeChangeCommand> command = ArgumentCaptor.forClass(GitWriteService.ProposeChangeCommand.class);
        verify(f.gitWriteService).proposeChange(command.capture());
        assertTrue(command.getValue().protectedEnvironment());
        verify(f.auditService).record(eq(ActorType.USER), eq("user-1"), eq("tool.change.proposed_pr"), eq("tool"), eq(tool.getId()),
                isNull(), any(), isNull(), any(), eq(ORG_ID), eq(PROJECT_ID), eq(ENV_ID));
    }

    @Test
    void settleChange_pullRequestOnlyMarksPending_directCommitAppliesAnchorsAndClearsTheMarker() {
        tool.setDescription("served");
        writes.settleChange(row, new ChangeProposalResult.PullRequest(1, "https://git.example.test/pr/1", "b"),
                () -> tool.setDescription("proposed"));
        assertEquals("served", tool.getDescription());
        assertEquals("https://git.example.test/pr/1", tool.getPendingPrUrl());

        writes.settleChange(row, new ChangeProposalResult.DirectCommit("c2", "b2"), () -> tool.setDescription("proposed"));
        assertEquals("proposed", tool.getDescription());
        assertNull(tool.getPendingPrUrl());
        assertEquals("b2", tool.getSourceBlobSha());
        assertEquals(SyncStatus.CLEAN, tool.getSyncStatus());

        writes.settleChange(row, new ChangeProposalResult.StaleBase("x", "y"), () -> tool.setDescription("stale"));
        assertEquals("proposed", tool.getDescription());
    }

    @Test
    void delete_gitlessStaleBase_isAStaleBaseForEveryTypeAndNeverASyncConflict() {
        f.stubGitlessEnvironmentAndProject();
        when(f.gitWriteService.deleteFile(any())).thenReturn(new GitWriteService.StaleBaseResult("other", "blob-1"));

        for (String entityType : List.of("agent", "tool", "function", "knowledgeBase")) {
            ChangeProposalResult result = writes.delete(writes.target(GITLESS_ENV_ID), row, tool.getFilePath(), "blob-1",
                    "Delete", "user-1", entityType, tool.getId(), null);
            assertTrue(result instanceof ChangeProposalResult.StaleBase, entityType);
        }
        verify(f.conflictNotificationPort, never()).notifyConflict(any());
        verify(tools, never()).deleteById(any());
    }

    @Test
    void delete_gitStaleBase_isReportedAsASyncConflict() {
        when(f.gitWriteService.deleteFile(any())).thenReturn(new GitWriteService.StaleBaseResult("other", "blob-1"));

        ChangeProposalResult result = writes.delete(writes.target(ENV_ID), row, tool.getFilePath(), "blob-1", "Delete",
                "user-1", "tool", tool.getId(), null);

        assertTrue(result instanceof ChangeProposalResult.StaleBase);
        verify(f.conflictNotificationPort).notifyConflict(any());
        verify(tools, never()).deleteById(any());
    }
}
