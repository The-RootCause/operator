package com.platform.api.controller;

import com.platform.application.knowledge.KnowledgeBaseTestQueryService;
import com.platform.application.knowledge.KnowledgeBaseTestQueryService.EnvironmentTestQueryResult;
import com.platform.application.knowledge.KnowledgeBaseTestQueryService.TestQueryResult;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Two "try retrieval as a chat" endpoints — no chat/generation call involved, both test retrieval
 * quality specifically (see {@link KnowledgeBaseTestQueryService}'s javadoc):
 *
 * <ul>
 *   <li>{@code POST /api/v1/knowledge-bases/{kbId}/test-query} — a single KB. Not nested under
 *       {@code /environments/{envId}/} — same convention as {@link KnowledgeBaseSourceController}:
 *       {@code kbId} alone already scopes the call, and this mirrors {@link
 *       ToolTestRunController}'s "kind/id in the body, run once, return a rich result" shape for a
 *       KB instead of a tool.
 *   <li>{@code POST /api/v1/environments/{envId}/knowledge-bases/test-query} — every published
 *       (sync status CLEAN), retrieval-enabled KB in the environment at once, grouped per KB (plus
 *       a single flat cross-KB ranking when — and only when — that's actually meaningful; see
 *       {@link KnowledgeBaseTestQueryService#queryEnvironment}'s javadoc).
 * </ul>
 */
@RestController
public class KnowledgeBaseTestQueryController {

    private final KnowledgeBaseTestQueryService knowledgeBaseTestQueryService;

    public KnowledgeBaseTestQueryController(KnowledgeBaseTestQueryService knowledgeBaseTestQueryService) {
        this.knowledgeBaseTestQueryService = knowledgeBaseTestQueryService;
    }

    /**
     * {@code rerankerId} (single-KB only): a re-ranker id of the KB's project to try instead of the
     * KB's own setting, or {@code "none"} for plain vector order; {@code compare: true} adds
     * {@code before} (vector order, topK) and {@code after} (re-ranked, rerankTopN) lists.
     */
    public record TestQueryRequest(String query, Integer maxResults, String rerankerId, Boolean compare) {
    }

    @PostMapping("/api/v1/knowledge-bases/{kbId}/test-query")
    public ResponseEntity<TestQueryResult> testQuery(@PathVariable UUID kbId, @RequestBody TestQueryRequest request) {
        TestQueryResult result = knowledgeBaseTestQueryService.query(kbId, request.query(), request.maxResults(),
                request.rerankerId(), Boolean.TRUE.equals(request.compare()));
        return ResponseEntity.ok(result);
    }

    @PostMapping("/api/v1/environments/{envId}/knowledge-bases/test-query")
    public ResponseEntity<EnvironmentTestQueryResult> testQueryEnvironment(
            @PathVariable UUID envId, @RequestBody TestQueryRequest request) {
        EnvironmentTestQueryResult result =
                knowledgeBaseTestQueryService.queryEnvironment(envId, request.query(), request.maxResults());
        return ResponseEntity.ok(result);
    }
}
