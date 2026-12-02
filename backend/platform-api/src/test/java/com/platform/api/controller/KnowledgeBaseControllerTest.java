package com.platform.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.knowledge.KnowledgeBaseDetail;
import com.platform.application.knowledge.KnowledgeBaseQueryService;
import com.platform.application.knowledge.KnowledgeIngestionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@code GET /api/v1/environments/{envId}/knowledge-base} is read-only: it never reaches the
 * git write path. With no knowledge base it is a 200 whose JSON body is {@code null} (not a 404, so
 * pages of a KB-less environment log no error).
 */
class KnowledgeBaseControllerTest {

    private KnowledgeBaseQueryService queryService;
    private GitChangeProposalService gitChangeProposalService;
    private KnowledgeIngestionService ingestionService;
    private KnowledgeBaseController controller;

    @BeforeEach
    void setUp() {
        queryService = mock(KnowledgeBaseQueryService.class);
        gitChangeProposalService = mock(GitChangeProposalService.class);
        ingestionService = mock(KnowledgeIngestionService.class);
        controller = new KnowledgeBaseController(queryService, gitChangeProposalService, ingestionService, new ObjectMapper());
    }

    @Test
    void getForEnvironment_withoutKnowledgeBase_is200NullAndCreatesNothing() {
        UUID envId = UUID.randomUUID();
        when(queryService.findForEnvironment(envId)).thenReturn(Optional.empty());

        ResponseEntity<Object> response = controller.getForEnvironment(envId);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(NullNode.getInstance(), response.getBody());
        verifyNoInteractions(gitChangeProposalService, ingestionService);
    }

    @Test
    void getForEnvironment_returnsTheExistingKnowledgeBaseWithoutWriting() {
        UUID envId = UUID.randomUUID();
        KnowledgeBaseDetail detail = mock(KnowledgeBaseDetail.class);
        when(queryService.findForEnvironment(envId)).thenReturn(Optional.of(detail));

        ResponseEntity<Object> response = controller.getForEnvironment(envId);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(detail, response.getBody());
        verifyNoInteractions(gitChangeProposalService, ingestionService);
    }
}
