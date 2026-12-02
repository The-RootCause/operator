package com.platform.api.controller;

import com.platform.api.web.NotFound;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.agent.AgentReachabilityQueryService;
import com.platform.application.tool.ToolQueryService;
import com.platform.domain.ToolKind;
import com.platform.domain.Tool;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Same pattern as {@link AgentController}, for tools. */
@RestController
public class ToolController {

    private final ToolQueryService toolQueryService;
    private final GitChangeProposalService gitChangeProposalService;
    private final AgentReachabilityQueryService agentReachabilityQueryService;

    public ToolController(
            ToolQueryService toolQueryService, GitChangeProposalService gitChangeProposalService,
            AgentReachabilityQueryService agentReachabilityQueryService) {
        this.toolQueryService = toolQueryService;
        this.gitChangeProposalService = gitChangeProposalService;
        this.agentReachabilityQueryService = agentReachabilityQueryService;
    }

    @GetMapping("/api/v1/environments/{envId}/tools")
    public List<Tool> list(@PathVariable UUID envId) {
        return toolQueryService.listByEnvironment(envId);
    }

    @GetMapping("/api/v1/environments/{envId}/tools/{toolId}")
    public ResponseEntity<Tool> get(@PathVariable UUID envId, @PathVariable UUID toolId) {
        return toolQueryService.get(envId, toolId).map(ResponseEntity::ok).orElseThrow(() -> NotFound.of("Tool", toolId));
    }

    /**
     * The delete safety check, tool side: which currently-reachable-from-Oracle agents hold a grant
     * on this tool ({@code agent_tool_grants}), each with that agent's own shortest Oracle path. An
     * agent holding a grant but not itself reachable from Oracle (e.g. orphaned) is excluded. Empty
     * {@code reachableVia} = safe to delete without a graph warning. See
     * {@link AgentReachabilityQueryService} for the shared BFS this and
     * {@link AgentController#reachability} both call into.
     */
    @GetMapping("/api/v1/environments/{envId}/tools/{toolId}/reachability")
    public AgentReachabilityQueryService.ToolReachability reachability(
            @PathVariable UUID envId, @PathVariable UUID toolId) {
        return agentReachabilityQueryService.getToolReachability(envId, toolId);
    }

    public record NewToolRequest(
            String name,
            String description,
            ToolKind kind,
            Map<String, Object> jsonSchema,
            Map<String, Object> implementationBinding,
            Map<String, Object> paramBindings,
            String triggerGuidance) {
    }

    @PostMapping("/api/v1/environments/{envId}/tools")
    public ResponseEntity<Map<String, Object>> create(
            @PathVariable UUID envId, @RequestBody NewToolRequest request, Authentication authentication) {
        var result = gitChangeProposalService.proposeNewTool(
                envId,
                new GitChangeProposalService.NewToolInput(
                        request.name(), request.description(), request.kind(),
                        request.jsonSchema(), request.implementationBinding(),
                        request.paramBindings(), request.triggerGuidance()),
                AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toCreateResponseEntity(result);
    }

    public record ToolChangeRequest(
            String description,
            ToolKind kind,
            Map<String, Object> jsonSchema,
            Map<String, Object> implementationBinding,
            Map<String, Object> paramBindings,
            String triggerGuidance,
            String baseCommitSha) {
    }

    @PutMapping("/api/v1/environments/{envId}/tools/{toolId}/changes")
    public ResponseEntity<Map<String, Object>> proposeChange(
            @PathVariable UUID envId, @PathVariable UUID toolId,
            @RequestBody ToolChangeRequest request, Authentication authentication) {
        ChangeProposalResult result = gitChangeProposalService.proposeToolChange(
                envId, toolId,
                new GitChangeProposalService.ToolChangeInput(
                        request.description(), request.kind(), request.jsonSchema(), request.implementationBinding(),
                        request.paramBindings(), request.triggerGuidance()),
                request.baseCommitSha(),
                AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toResponseEntity(result);
    }

    /**
     * Deletes the tool: a real git commit removing {@code tools/<slug>/tool.yaml} (direct commit
     * or, in a protected environment, a pull request proposing the removal — see
     * {@code ToolDefinitionWriter#deleteTool}), then the Postgres row. Same three-way response
     * mapping as {@link #proposeChange} ({@link ChangeProposalResponses#toResponseEntity}): 200 for
     * a direct commit, 202 for a pending PR, 409 {@code STALE_BASE} if the file changed underneath
     * the caller (in which case neither the git file nor the Postgres row is touched).
     */
    @DeleteMapping("/api/v1/environments/{envId}/tools/{toolId}")
    public ResponseEntity<Map<String, Object>> delete(
            @PathVariable UUID envId, @PathVariable UUID toolId, Authentication authentication) {
        ChangeProposalResult result = gitChangeProposalService.deleteTool(
                envId, toolId, AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toResponseEntity(result);
    }
}
