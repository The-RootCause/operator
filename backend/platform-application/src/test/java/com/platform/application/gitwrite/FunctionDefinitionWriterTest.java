package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.sync.write.GitWriteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;
import java.util.UUID;

import static com.platform.application.gitwrite.GitWriteFixture.ENV_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Function creates settle their placeholder row like every other definition type. */
class FunctionDefinitionWriterTest {

    private static final String PR_URL = "https://git.example.test/pr/9";

    private GitWriteFixture f;
    private FunctionRepository functions;
    private JsonNode definition;

    @BeforeEach
    void setUp() throws Exception {
        f = new GitWriteFixture();
        functions = mock(FunctionRepository.class);
        f.functionRepository.set(functions);
        when(functions.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        when(functions.save(any(FunctionEntity.class))).thenAnswer(invocation -> {
            FunctionEntity entity = invocation.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            return entity;
        });
        definition = new ObjectMapper().readTree("""
                {"slug": "tag-topic", "name": "Tag topic", "description": "Tags the topic", "on": ["conversation.ended"], "steps": []}
                """);
    }

    @Test
    void createProposedAsPullRequest_recordsThePendingPrUrl() {
        f.protectEnvironment();

        GitChangeProposalService.NewEntityResult result = f.functions.proposeNewFunction(ENV_ID, definition, "user-1");

        assertTrue(result.changeResult() instanceof ChangeProposalResult.PullRequest);
        FunctionEntity saved = captureLastSaved();
        assertEquals(result.id(), saved.getId());
        assertEquals(SyncStatus.DIRTY, saved.getSyncStatus());
        assertEquals(PR_URL, saved.getPendingPrUrl());
        verify(functions, never()).deleteById(result.id());
    }

    @Test
    void createDirectCommit_anchorsThePlaceholderClean() {
        when(f.gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("commit-1", "blob-1"));

        GitChangeProposalService.NewEntityResult result = f.functions.proposeNewFunction(ENV_ID, definition, "user-1");

        assertTrue(result.changeResult() instanceof ChangeProposalResult.DirectCommit);
        FunctionEntity saved = captureLastSaved();
        assertEquals(SyncStatus.CLEAN, saved.getSyncStatus());
        assertEquals("blob-1", saved.getSourceBlobSha());
        assertNull(saved.getPendingPrUrl());
    }

    private FunctionEntity captureLastSaved() {
        ArgumentCaptor<FunctionEntity> captor = ArgumentCaptor.forClass(FunctionEntity.class);
        verify(functions, atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }
}
