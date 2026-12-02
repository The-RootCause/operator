package com.platform.api.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.platform.api.web.NotFound;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.knowledge.KnowledgeBaseReindexResult;
import com.platform.application.knowledge.KnowledgeIngestionService;
import com.platform.application.knowledge.KnowledgeBaseDetail;
import com.platform.application.knowledge.KnowledgeBaseQueryService;
import com.platform.application.knowledge.KnowledgeBaseSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Same read-controller pattern as {@link AgentController}/{@link ToolController}, for knowledge
 * bases, now with the same git-backed create/edit endpoints those two have (create/edit write
 * {@code knowledge/<slug>/kb.yaml} via {@link GitChangeProposalService}), plus a delete endpoint
 * (removes kb.yaml through the change path, see {@code KnowledgeBaseDefinitionWriter#deleteKnowledgeBase})
 * and a real reindex action backed by
 * {@link KnowledgeIngestionService} (genuinely re-fetches + re-embeds, synchronously — see that
 * class's javadoc). Source (kb_sources) CRUD lives in the sibling
 * {@link KnowledgeBaseSourceController}.
 */
@RestController
public class KnowledgeBaseController {

    private final KnowledgeBaseQueryService knowledgeBaseQueryService;
    private final GitChangeProposalService gitChangeProposalService;
    private final KnowledgeIngestionService knowledgeIngestionService;
    private final ObjectMapper objectMapper;

    public KnowledgeBaseController(
            KnowledgeBaseQueryService knowledgeBaseQueryService,
            GitChangeProposalService gitChangeProposalService,
            KnowledgeIngestionService knowledgeIngestionService,
            ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.knowledgeBaseQueryService = knowledgeBaseQueryService;
        this.gitChangeProposalService = gitChangeProposalService;
        this.knowledgeIngestionService = knowledgeIngestionService;
    }

    @GetMapping("/api/v1/environments/{envId}/knowledge-bases")
    public List<KnowledgeBaseSummary> list(@PathVariable UUID envId) {
        return knowledgeBaseQueryService.listByEnvironment(envId);
    }

    /**
     * Singular, no {@code {kbId}}: an environment has at most one knowledge base (see
     * {@code KnowledgeBaseDefinitionWriter#proposeNewKnowledgeBase}'s one-per-environment enforcement).
     * Returns it, or 200 with the JSON body {@code null} when the environment has none yet ("no
     * knowledge base yet" is a normal state, not an error, so pages don't log a 404 for it; an unknown
     * environment is still a 404). Read-only: it never creates a knowledge base (definitions are
     * git-primary, so a read must not produce a {@code kb.yaml} commit). Creating one is the explicit
     * {@code POST /api/v1/environments/{envId}/knowledge-bases}.
     */
    @GetMapping("/api/v1/environments/{envId}/knowledge-base")
    @Operation(summary = "The environment's knowledge base, or null when it has none yet",
            responses = @ApiResponse(responseCode = "200",
                    description = "The knowledge base, or the JSON value null when the environment has none yet",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = KnowledgeBaseDetail.class, types = {"object", "null"}))))
    public ResponseEntity<Object> getForEnvironment(@PathVariable UUID envId) {
        // NullNode, not a null body: Spring writes nothing for a null body; Jackson writes NullNode as `null`.
        return ResponseEntity.ok(knowledgeBaseQueryService.findForEnvironment(envId)
                .<Object>map(kb -> kb)
                .orElse(NullNode.getInstance()));
    }

    @GetMapping("/api/v1/environments/{envId}/knowledge-bases/{kbId}")
    public ResponseEntity<KnowledgeBaseDetail> get(@PathVariable UUID envId, @PathVariable UUID kbId) {
        return knowledgeBaseQueryService.get(envId, kbId).map(ResponseEntity::ok).orElseThrow(() -> NotFound.of("Knowledge base", kbId));
    }

    /** {@code embeddingModelConfigId} is a raw {@code ModelConfig.id} UUID string (same convention as an agent's {@code modelConfigRef}), nullable. */
    public record NewKnowledgeBaseRequest(String name, String embeddingModelConfigId, Map<String, Object> chunkingConfig) {
    }

    @PostMapping("/api/v1/environments/{envId}/knowledge-bases")
    public ResponseEntity<Map<String, Object>> create(
            @PathVariable UUID envId, @RequestBody NewKnowledgeBaseRequest request, Authentication authentication) {
        var result = gitChangeProposalService.proposeNewKnowledgeBase(
                envId,
                new GitChangeProposalService.NewKnowledgeBaseInput(request.name(), request.embeddingModelConfigId(), request.chunkingConfig()),
                AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toCreateResponseEntity(result);
    }

    /**
     * {@code vectorDatabaseId}: a vector store connection id, or JSON {@code null} for the built-in
     * store; omitted = unchanged. {@code retrieval}: {@code {topK, minScore, rerankerId, rerankTopN,
     * rerankMinScore}}, JSON {@code null} = reset to defaults; omitted = unchanged.
     */
    public record KnowledgeBaseChangeRequest(String embeddingModelConfigId, Map<String, Object> chunkingConfig, String baseCommitSha,
                                             JsonNode vectorDatabaseId, JsonNode retrieval) {
    }

    @PutMapping("/api/v1/environments/{envId}/knowledge-bases/{kbId}/changes")
    public ResponseEntity<Map<String, Object>> proposeChange(
            @PathVariable UUID envId, @PathVariable UUID kbId,
            @RequestBody KnowledgeBaseChangeRequest request, Authentication authentication) {
        ChangeProposalResult result = gitChangeProposalService.proposeKnowledgeBaseChange(
                envId, kbId,
                new GitChangeProposalService.KnowledgeBaseChangeInput(request.embeddingModelConfigId(), request.chunkingConfig(),
                        integrationChange(request.vectorDatabaseId(), request.retrieval())),
                request.baseCommitSha(),
                AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toResponseEntity(result);
    }

    /**
     * Partial update of a KB's settings — the "existing DTO + PATCH" of docs/integrations-contract.md.
     * Every field is optional; omitted ones keep their current value (unlike PUT .../changes, where
     * {@code embeddingModelConfigId}/{@code chunkingConfig} are full replacements). Goes through the
     * same git-backed write (kb.yaml) as PUT .../changes.
     */
    public record KnowledgeBasePatchRequest(JsonNode embeddingModelConfigId, JsonNode chunkingConfig, String baseCommitSha,
                                            JsonNode vectorDatabaseId, JsonNode retrieval) {
    }

    @PatchMapping("/api/v1/environments/{envId}/knowledge-bases/{kbId}")
    public ResponseEntity<Map<String, Object>> patch(
            @PathVariable UUID envId, @PathVariable UUID kbId,
            @RequestBody KnowledgeBasePatchRequest request, Authentication authentication) {
        KnowledgeBaseDetail current = knowledgeBaseQueryService.get(envId, kbId)
                .orElseThrow(() -> new NoSuchElementException("Knowledge base not found"));
        String embeddingRef = request.embeddingModelConfigId() == null
                ? (current.embeddingModelConfigId() == null ? null : current.embeddingModelConfigId().toString())
                : (request.embeddingModelConfigId().isNull() ? null : request.embeddingModelConfigId().asText());
        JsonNode chunkingNode = request.chunkingConfig() == null ? current.chunkingConfig() : request.chunkingConfig();
        Map<String, Object> chunking = chunkingNode == null || chunkingNode.isNull() ? null
                : objectMapper.convertValue(chunkingNode, new TypeReference<Map<String, Object>>() { });
        String base = request.baseCommitSha() != null ? request.baseCommitSha() : current.sourceBlobSha();
        ChangeProposalResult result = gitChangeProposalService.proposeKnowledgeBaseChange(
                envId, kbId,
                new GitChangeProposalService.KnowledgeBaseChangeInput(embeddingRef, chunking,
                        integrationChange(request.vectorDatabaseId(), request.retrieval())),
                base, AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toResponseEntity(result);
    }

    private static GitChangeProposalService.IntegrationChange integrationChange(JsonNode vectorDatabaseId, JsonNode retrieval) {
        boolean setStore = vectorDatabaseId != null;
        UUID storeId = null;
        if (setStore && !vectorDatabaseId.isNull() && !vectorDatabaseId.asText().isBlank() && !"builtin".equals(vectorDatabaseId.asText())) {
            try {
                storeId = UUID.fromString(vectorDatabaseId.asText());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("vectorDatabaseId must be a UUID or null");
            }
        }
        return new GitChangeProposalService.IntegrationChange(setStore, storeId, retrieval != null, retrieval);
    }

    @DeleteMapping("/api/v1/environments/{envId}/knowledge-bases/{kbId}")
    public ResponseEntity<?> delete(@PathVariable UUID envId, @PathVariable UUID kbId, Authentication authentication) {
        var result = gitChangeProposalService.deleteKnowledgeBase(envId, kbId, AuthenticatedPrincipals.principalId(authentication));
        // 204 once deleted; a pull request (202) or a stale base (409) answers like every other definition delete.
        return result instanceof ChangeProposalResult.DirectCommit
                ? ResponseEntity.noContent().build()
                : ChangeProposalResponses.toResponseEntity(result);
    }

    @PostMapping("/api/v1/environments/{envId}/knowledge-bases/{kbId}/reindex")
    public ResponseEntity<KnowledgeBaseReindexResult> reindex(
            @PathVariable UUID envId, @PathVariable UUID kbId, Authentication authentication) {
        if (knowledgeBaseQueryService.get(envId, kbId).isEmpty()) {
            throw NotFound.of("Knowledge base", kbId);
        }
        KnowledgeBaseReindexResult result = knowledgeIngestionService.reindex(kbId, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.ok(result);
    }
}
