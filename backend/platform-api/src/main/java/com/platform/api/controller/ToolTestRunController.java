package com.platform.api.controller;

import com.platform.api.security.OrgAccess;
import com.platform.api.security.OrgNotFoundException;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.tool.ToolTestRunService;
import com.platform.application.tool.ToolTestRunService.TestRunResult;
import com.platform.domain.ToolKind;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * {@code POST /api/v1/tools/test-run} — mirrors {@link ModelConfigController#testConnection}
 * exactly: takes a full draft tool definition inline (not by id, since it must work before a tool
 * is ever saved) and runs it once, returning its output/console/timing/error. Not
 * environment-scoped as a path segment because {@code environmentId} is itself an optional field
 * of the request body (a tool can be test-run standalone, with the {@code vars}/{@code state}
 * namespaces simply resolving empty — see {@link ToolTestRunService}).
 *
 * <p>The HTTP status is always 200 (matching {@code testConnection}'s documented convention) except
 * for an unsupported {@code kind} (only {@code HTTP}/{@code JAVASCRIPT} are testable here), which
 * 400s via {@code GlobalExceptionHandler}'s {@code IllegalArgumentException} mapping — whether the
 * tool call itself succeeded is carried in {@link TestRunResult#success()}, not the status code.
 */
@RestController
public class ToolTestRunController {

    private final ToolTestRunService toolTestRunService;
    private final OrgAccess orgAccess;

    public ToolTestRunController(ToolTestRunService toolTestRunService, OrgAccess orgAccess) {
        this.toolTestRunService = toolTestRunService;
        this.orgAccess = orgAccess;
    }

    public record TestRunRequest(
            ToolKind kind, JsonNode jsonSchema, JsonNode implementationBinding, JsonNode paramBindings, JsonNode input,
            UUID environmentId, UUID conversationId) {
    }

    @PostMapping("/api/v1/tools/test-run")
    public ResponseEntity<TestRunResult> testRun(@RequestBody TestRunRequest request) {
        // Body-scoped: the central OrgAccessInterceptor only sees path variables.
        if (request.environmentId() != null) {
            orgAccess.requireMemberOfEnvironment(request.environmentId());
        }
        if (request.conversationId() != null) {
            orgAccess.requireMember(orgAccess.resolver().ofConversation(request.conversationId())
                    .orElseThrow(OrgNotFoundException::new));
        }
        TestRunResult result = toolTestRunService.run(
                request.kind(), request.jsonSchema(), request.implementationBinding(), request.paramBindings(),
                request.input(), request.environmentId(), request.conversationId());
        return ResponseEntity.ok(result);
    }
}
