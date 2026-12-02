package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.security.access.prepost.PreAuthorize;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.merge.EnvironmentMergeQueryService;
import com.platform.application.merge.MergeExecutionResult;
import com.platform.application.merge.MergePreviewResult;
import com.platform.application.merge.gitless.GitlessConflictService;
import com.platform.application.sync.SyncConflictService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Thin controller over {@link EnvironmentMergeQueryService}/{@link SyncConflictService}.
 * {@code envId} is always the merge <em>source</em>; the target environment is passed explicitly
 * (as a query param on the preview GET, as a body field on the merge POST) since a merge is
 * inherently a two-environment operation and neither side is implied by the URL alone.
 */
@RestController
public class MergeController {

    private final EnvironmentMergeQueryService environmentMergeQueryService;
    private final SyncConflictService syncConflictService;

    public MergeController(
            EnvironmentMergeQueryService environmentMergeQueryService,
            SyncConflictService syncConflictService) {
        this.environmentMergeQueryService = environmentMergeQueryService;
        this.syncConflictService = syncConflictService;
    }

    @GetMapping("/api/v1/environments/{envId}/merge-preview")
    public MergePreviewResult mergePreview(
            @PathVariable UUID envId, @RequestParam UUID targetEnvironmentId) {
        return environmentMergeQueryService.previewMerge(envId, targetEnvironmentId);
    }

    public record MergeRequest(UUID targetEnvironmentId, boolean viaPullRequest) {
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/environments/{envId}/merge")
    public ResponseEntity<Map<String, Object>> merge(
            @PathVariable UUID envId, @RequestBody MergeRequest request, Authentication authentication) {
        MergeExecutionResult result = environmentMergeQueryService.executeMerge(
                envId, request.targetEnvironmentId(), request.viaPullRequest(),
                AuthenticatedPrincipals.principalId(authentication));
        return toResponseEntity(result);
    }

    private static ResponseEntity<Map<String, Object>> toResponseEntity(MergeExecutionResult result) {
        return switch (result) {
            case MergeExecutionResult.Succeeded succeeded -> ResponseEntity.ok(Map.of(
                    "status", "MERGED",
                    "mergeCommitSha", succeeded.mergeCommitSha()));
            case MergeExecutionResult.Conflict conflict -> ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "status", "CONFLICT",
                    "conflictingFiles", conflict.conflictingFiles()));
            case MergeExecutionResult.PullRequestCreated pullRequest -> ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                    "status", "PULL_REQUEST",
                    "prNumber", pullRequest.prNumber(),
                    "prUrl", pullRequest.prUrl()));
        };
    }

    /**
     * The environments {@code envId} can be merged with: its direct fork parent/children for a
     * gitless project (the only pairs a gitless merge accepts — parent first, the natural default),
     * every other environment for a git-backed one.
     */
    @GetMapping("/api/v1/environments/{envId}/merge-targets")
    public List<EnvironmentMergeQueryService.MergeTarget> mergeTargets(@PathVariable UUID envId) {
        return environmentMergeQueryService.mergeTargets(envId);
    }

    /** Open conflicts, plus gitless merge conflicts already resolved and waiting for the next merge. */
    @GetMapping("/api/v1/environments/{envId}/conflicts")
    public List<SyncConflictService.ConflictSummary> conflicts(@PathVariable UUID envId) {
        return syncConflictService.listOpen(envId);
    }

    /**
     * Enriches a conflict's bare base/ours/theirs blob shas with real file content and, best-effort,
     * the commit that produced each side (message/author/date) — provider-agnostic for GitHub or
     * Gitea; see {@link SyncConflictService#detail(UUID)}'s javadoc for the exact supported
     * provider set and the null-handling contract each {@code ConflictSide} field carries.
     */
    @GetMapping("/api/v1/conflicts/{conflictId}/detail")
    public SyncConflictService.ConflictDetail conflictDetail(@PathVariable UUID conflictId) {
        return syncConflictService.detail(conflictId);
    }

    /**
     * @param resolutionStrategy git sync conflicts: a recorded label ({@code keep-source} /
     *                           {@code keep-target} / {@code manual}). Gitless merge conflicts:
     *                           {@code keep-source}, {@code keep-target} or {@code fields}.
     * @param fields             gitless {@code fields} only: one choice per conflicting path —
     *                           {@code {path, choice: SOURCE|TARGET|CUSTOM, value?}}
     */
    public record ResolveConflictRequest(String resolutionStrategy, List<FieldChoiceRequest> fields) {
    }

    public record FieldChoiceRequest(String path, String choice, JsonNode value) {
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/conflicts/{conflictId}/resolve")
    public ResponseEntity<SyncConflictService.ConflictSummary> resolveConflict(
            @PathVariable UUID conflictId, @RequestBody ResolveConflictRequest request, Authentication authentication) {
        List<GitlessConflictService.FieldChoice> choices = request.fields() == null ? List.of()
                : request.fields().stream().map(f -> new GitlessConflictService.FieldChoice(f.path(), f.choice(), f.value())).toList();
        SyncConflictService.ConflictSummary summary = syncConflictService.resolve(
                conflictId, request.resolutionStrategy(), choices, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.ok(summary);
    }
}
