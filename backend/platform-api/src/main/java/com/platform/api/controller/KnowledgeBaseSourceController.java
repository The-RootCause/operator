package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.agent.RelationWriteResult;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.knowledge.KbSourceService;
import com.platform.application.knowledge.KbSourceService.BatchItemResult;
import com.platform.application.knowledge.KbSourceView;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

/**
 * Full CRUD for a knowledge base's sources, through the KB's git change path (see
 * {@link KbSourceService}'s javadoc): a direct commit or gitless write is 201/200/204 with the
 * served row, a pull request on a protected branch is 202 with {@code Location} /
 * {@code X-Pending-Pr-Url} and no row (nothing changes until it merges), and a kb.yaml that changed
 * underneath is 409 {@code STALE_BASE}. Not nested under {@code /environments/{envId}/...} like most other resources here
 * — {@code kbId} alone already scopes a source to its knowledge base (and transitively its
 * environment), matching the task's requested {@code /api/v1/knowledge-bases/{kbId}/sources[/{id}]}
 * shape.
 */
@RestController
public class KnowledgeBaseSourceController {

    private final KbSourceService kbSourceService;

    public KnowledgeBaseSourceController(KbSourceService kbSourceService) {
        this.kbSourceService = kbSourceService;
    }

    /** {@code sourceType} is one of {@code GIT_FILE}/{@code URL}/{@code UPLOADED_OBJECT} (see {@code com.platform.domain.KbSourceType}). */
    public record KbSourceRequest(String sourceType, String uri) {
    }

    @PostMapping("/api/v1/knowledge-bases/{kbId}/sources")
    public ResponseEntity<KbSourceView> create(
            @PathVariable UUID kbId, @RequestBody KbSourceRequest request, Authentication authentication) {
        return created(kbSourceService.create(
                kbId, request.sourceType(), request.uri(), AuthenticatedPrincipals.principalId(authentication)));
    }

    /** {@link ChangeProposalResponses#forRelationWrite}, with 201 instead of 200 for a row created right away. */
    private static ResponseEntity<KbSourceView> created(RelationWriteResult<KbSourceView> result) {
        if (result.change() instanceof ChangeProposalResult.DirectCommit) {
            return ResponseEntity.status(HttpStatus.CREATED).body(result.value());
        }
        return ChangeProposalResponses.forRelationWrite(result);
    }

    /** {@code urls} — one {@code URL}-kind source is created per entry; each is validated/reported independently, never all-or-nothing. */
    public record BatchUrlSourceRequest(List<String> urls) {
    }

    public record BatchUrlSourceResponse(int total, int succeeded, int failed, List<BatchItemResult> results) {
    }

    @PostMapping("/api/v1/knowledge-bases/{kbId}/sources/batch")
    public ResponseEntity<BatchUrlSourceResponse> createBatch(
            @PathVariable UUID kbId, @RequestBody BatchUrlSourceRequest request, Authentication authentication) {
        KbSourceService.BatchResult batch = kbSourceService.createBatch(
                kbId, request.urls(), AuthenticatedPrincipals.principalId(authentication));
        List<BatchItemResult> results = batch.results();
        long succeeded = results.stream().filter(BatchItemResult::success).count();
        BatchUrlSourceResponse response =
                new BatchUrlSourceResponse(results.size(), (int) succeeded, results.size() - (int) succeeded, results);
        if (batch.change() == null || batch.change() instanceof ChangeProposalResult.DirectCommit) {
            return ResponseEntity.status(HttpStatus.CREATED).body(response);
        }
        return ChangeProposalResponses.forRelationWrite(new RelationWriteResult<>(response, batch.change()));
    }

    /**
     * Real file upload for an {@code UPLOADED_OBJECT}-kind source — {@code multipart/form-data},
     * field name {@code file}. Accepts {@code .pdf}/{@code .txt}/{@code .md} only (rejected
     * otherwise with a 400, see {@link com.platform.application.knowledge.KbUploadStorageService}),
     * capped at that class's {@code MAX_UPLOAD_BYTES} (20MB). The file is stored on local disk (see
     * that class's javadoc for the storage convention — no S3/object-store service exists in this
     * self-hosted stack); the resulting source's content is fetched back off disk and
     * chunked/embedded on the KB's next reindex, same "register the ref now, ingest at reindex
     * time" convention {@link #create}/{@link #createBatch} already follow for the other source
     * kinds.
     */
    @PostMapping(value = "/api/v1/knowledge-bases/{kbId}/sources/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<KbSourceView> upload(
            @PathVariable UUID kbId, @RequestParam("file") MultipartFile file, Authentication authentication) {
        return created(kbSourceService.createUploadedSource(
                kbId, file, AuthenticatedPrincipals.principalId(authentication)));
    }

    @PutMapping("/api/v1/knowledge-bases/{kbId}/sources/{sourceId}")
    public ResponseEntity<KbSourceView> update(
            @PathVariable UUID kbId, @PathVariable UUID sourceId,
            @RequestBody KbSourceRequest request, Authentication authentication) {
        return ChangeProposalResponses.forRelationWrite(kbSourceService.update(
                kbId, sourceId, request.sourceType(), request.uri(), AuthenticatedPrincipals.principalId(authentication)));
    }

    @DeleteMapping("/api/v1/knowledge-bases/{kbId}/sources/{sourceId}")
    public ResponseEntity<Void> delete(@PathVariable UUID kbId, @PathVariable UUID sourceId, Authentication authentication) {
        return ChangeProposalResponses.forRelationWrite(
                kbSourceService.delete(kbId, sourceId, AuthenticatedPrincipals.principalId(authentication)));
    }
}
