package com.platform.api.controller;

import com.platform.application.agent.RelationWriteResult;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService.NewEntityResult;
import com.platform.application.gitwrite.StaleBaseException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Maps {@link ChangeProposalResult}'s three variants onto the HTTP responses the frontend
 * expects for {@code PUT .../changes}: a direct commit is 200, a pull-request
 * proposal is 202 (Location header + PR details in the body), and a stale base is 409 with the
 * {@code {errorCode:"STALE_BASE", currentHeadSha, yourBaseSha}} shape.
 */
final class ChangeProposalResponses {

    private ChangeProposalResponses() {
    }

    static ResponseEntity<Map<String, Object>> toResponseEntity(ChangeProposalResult result) {
        return switch (result) {
            case ChangeProposalResult.DirectCommit direct -> {
                // A plain HashMap, not Map.of: Map.of throws NPE on a null value, and
                // direct.newBlobSha() is genuinely null for a delete's DirectCommit (there is no
                // new blob after removing a file — see GitWriteService.deleteFile/GitProviderPort's
                // deleteFile javadoc) — a real bug this hit the first time DELETE .../tools/{id}
                // was exercised against a live backend.
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("syncStatus", "CLEAN");
                body.put("sourceCommitSha", direct.newCommitSha());
                body.put("sourceBlobSha", direct.newBlobSha());
                yield ResponseEntity.ok(body);
            }
            case ChangeProposalResult.PullRequest pr -> ResponseEntity.status(HttpStatus.ACCEPTED)
                    .header(HttpHeaders.LOCATION, pr.prUrl())
                    .body(Map.of(
                            "syncStatus", "DIRTY",
                            "pendingPrUrl", pr.prUrl(),
                            "prNumber", pr.prNumber(),
                            "branchName", pr.branchName()));
            case ChangeProposalResult.StaleBase stale -> ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "errorCode", "STALE_BASE",
                    "currentHeadSha", stale.currentHeadSha() == null ? "" : stale.currentHeadSha(),
                    "yourBaseSha", stale.yourBaseSha() == null ? "" : stale.yourBaseSha()));
        };
    }

    /**
     * A relation write (tool grants, KB links, subagent edges, handoff switch) that went through the
     * agent's change path: 200 with the body for a direct commit / gitless write, 202 with the same
     * body plus {@code Location} / {@code X-Pending-Pr-Url} for a pull request (the served state is
     * unchanged until it merges), 409 {@code STALE_BASE} (via {@link
     * com.platform.application.gitwrite.StaleBaseException}) when agent.yaml changed underneath.
     */
    static <T> ResponseEntity<T> forRelationWrite(RelationWriteResult<T> result) {
        return switch (result.change()) {
            case ChangeProposalResult.DirectCommit direct -> result.value() == null
                    ? ResponseEntity.noContent().build()
                    : ResponseEntity.ok(result.value());
            case ChangeProposalResult.PullRequest pr -> ResponseEntity.status(HttpStatus.ACCEPTED)
                    .header(HttpHeaders.LOCATION, pr.prUrl())
                    .header("X-Pending-Pr-Url", pr.prUrl())
                    .body(result.value());
            case ChangeProposalResult.StaleBase stale -> throw new StaleBaseException(
                    stale.currentHeadSha(), stale.yourBaseSha());
        };
    }

    /** Same mapping as {@link #toResponseEntity}, plus the newly-generated {@code id} in the body so the caller can navigate to it; a direct commit is 201 instead of 200. */
    static ResponseEntity<Map<String, Object>> toCreateResponseEntity(NewEntityResult result) {
        ResponseEntity<Map<String, Object>> base = toResponseEntity(result.changeResult());
        if (result.changeResult() instanceof ChangeProposalResult.StaleBase) {
            return base;
        }
        Map<String, Object> body = new LinkedHashMap<>(base.getBody());
        body.put("id", result.id().toString());
        HttpStatus status = base.getStatusCode().value() == 200 ? HttpStatus.CREATED : HttpStatus.valueOf(base.getStatusCode().value());
        return ResponseEntity.status(status).headers(base.getHeaders()).body(body);
    }
}
