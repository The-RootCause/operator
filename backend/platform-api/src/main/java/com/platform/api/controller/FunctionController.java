package com.platform.api.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.function.FunctionService;
import com.platform.application.function.FunctionViews;
import com.platform.application.lifecycle.ConversationLifecycleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Functions (docs/functions.md): git-backed definitions (same write flow as {@link ToolController}:
 * 201/200 direct commit, 202 pull request, 409 {@code STALE_BASE}; plus the test-first rule, 409
 * {@code test_required}), validation, draft tests, manual runs and run history. Membership comes
 * from {@code OrgAccessInterceptor}: {@code envId}, {@code runId} under {@code /api/v1/function-runs/}
 * and {@code id} under {@code /api/v1/conversations/}.
 */
@RestController
@Tag(name = "Functions", description = "Deterministic step pipelines over transcripts")
public class FunctionController {

    private final FunctionService functionService;
    private final ConversationLifecycleService conversationLifecycleService;

    public FunctionController(FunctionService functionService, ConversationLifecycleService conversationLifecycleService) {
        this.functionService = functionService;
        this.conversationLifecycleService = conversationLifecycleService;
    }

    @GetMapping("/api/v1/environments/{envId}/functions")
    public List<FunctionViews.FunctionSummary> list(@PathVariable UUID envId) {
        return functionService.list(envId);
    }

    @GetMapping("/api/v1/environments/{envId}/functions/{functionId}")
    public FunctionViews.FunctionDto get(@PathVariable UUID envId, @PathVariable UUID functionId) {
        return functionService.get(envId, functionId);
    }

    public record FunctionWriteRequest(JsonNode definition, String baseCommitSha, String testRunId) {
    }

    @Operation(summary = "Create a function", description = "Needs a passing `testRunId` from `/functions/test` "
            + "for the same definition (else 409 `test_required`). 201 direct commit, 202 pull request.")
    @PostMapping("/api/v1/environments/{envId}/functions")
    public ResponseEntity<Map<String, Object>> create(@PathVariable UUID envId, @RequestBody FunctionWriteRequest request,
                                                      Authentication authentication) {
        return ChangeProposalResponses.toCreateResponseEntity(functionService.create(envId,
                request.definition(), request.testRunId(), AuthenticatedPrincipals.principalId(authentication)));
    }

    @Operation(summary = "Change a function", description = "Full replacement of the definition (slug is immutable). "
            + "Needs a passing `testRunId`; `baseCommitSha` = the `sourceBlobSha` the editor loaded (409 `STALE_BASE`).")
    @PutMapping("/api/v1/environments/{envId}/functions/{functionId}/changes")
    public ResponseEntity<Map<String, Object>> change(@PathVariable UUID envId, @PathVariable UUID functionId,
                                                      @RequestBody FunctionWriteRequest request,
                                                      Authentication authentication) {
        return ChangeProposalResponses.toResponseEntity(functionService.change(envId, functionId, request.definition(),
                request.baseCommitSha(), request.testRunId(), AuthenticatedPrincipals.principalId(authentication)));
    }

    @DeleteMapping("/api/v1/environments/{envId}/functions/{functionId}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable UUID envId, @PathVariable UUID functionId,
                                                      Authentication authentication) {
        return ChangeProposalResponses.toResponseEntity(
                functionService.delete(envId, functionId, AuthenticatedPrincipals.principalId(authentication)));
    }

    public record FunctionValidateRequest(JsonNode definition) {
    }

    @PostMapping("/api/v1/environments/{envId}/functions/validate")
    public FunctionViews.ValidationResult validate(@PathVariable UUID envId, @RequestBody FunctionValidateRequest request) {
        return functionService.validate(envId, request.definition());
    }

    public record FunctionTestRequest(JsonNode definition, UUID transcriptId, JsonNode params, String trigger, Boolean sideEffects) {
    }

    @Operation(summary = "Test a draft function", description = "Runs the definition without saving it. `set_state`, "
            + "`webhook` and `call_tool` are DRY unless `sideEffects: true`. Returns the run plus a `testRunId` for "
            + "create/change. 400 `INVALID_FUNCTION` with `errors` for an invalid definition.")
    @PostMapping("/api/v1/environments/{envId}/functions/test")
    public FunctionViews.FunctionRunDto test(@PathVariable UUID envId, @RequestBody FunctionTestRequest request,
                                             Authentication authentication) {
        return functionService.test(envId, new FunctionService.TestRequest(request.definition(), request.transcriptId(),
                        request.params(), request.trigger(), Boolean.TRUE.equals(request.sideEffects())),
                AuthenticatedPrincipals.principalId(authentication));
    }

    public record FunctionRunRequest(UUID transcriptId, JsonNode params, @JsonProperty("wait") Boolean waitForResult) {
    }

    @Operation(summary = "Run a function now", description = "`wait` (default true) blocks up to 60 s; a run still "
            + "going is returned as RUNNING (poll `GET /api/v1/function-runs/{runId}`).")
    @PostMapping("/api/v1/environments/{envId}/functions/{functionId}/runs")
    public FunctionViews.FunctionRunDto run(@PathVariable UUID envId, @PathVariable UUID functionId,
                                            @RequestBody(required = false) FunctionRunRequest request,
                                            Authentication authentication) {
        FunctionRunRequest body = request == null ? new FunctionRunRequest(null, null, null) : request;
        return functionService.runManual(envId, functionId, body.transcriptId(), body.params(),
                body.waitForResult() == null || body.waitForResult(), AuthenticatedPrincipals.principalId(authentication));
    }

    @GetMapping("/api/v1/environments/{envId}/functions/{functionId}/runs")
    public List<FunctionViews.FunctionRunSummary> runs(@PathVariable UUID envId, @PathVariable UUID functionId,
                                                       @RequestParam(required = false) Integer limit,
                                                       @RequestParam(required = false) Instant before) {
        return functionService.listRuns(envId, functionId, limit, before);
    }

    @GetMapping("/api/v1/function-runs/{runId}")
    public FunctionViews.FunctionRunDto getRun(@PathVariable UUID runId) {
        return functionService.getRun(runId);
    }

    @GetMapping("/api/v1/conversations/{id}/function-runs")
    public List<FunctionViews.FunctionRunSummary> conversationRuns(@PathVariable UUID id,
                                                                   @RequestParam(required = false) Integer limit) {
        return functionService.listConversationRuns(id, limit);
    }

    public record ConversationEndRequest(String reason) {
    }

    @Operation(summary = "End a conversation", description = "Marks the transcript ENDED (a live handoff and a live V4 "
            + "session are ended too), delivers `conversation.ended` and fires `transcript.ended` functions. "
            + "Idempotent. An ended conversation takes no new chat turns.")
    @PostMapping("/api/v1/conversations/{id}/end")
    public ConversationLifecycleService.EndResult end(@PathVariable UUID id, @RequestBody(required = false) ConversationEndRequest request,
                                                      Authentication authentication) {
        return conversationLifecycleService.end(id, request == null ? null : request.reason(),
                AuthenticatedPrincipals.principalId(authentication));
    }
}
