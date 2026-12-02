package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.agent.AgentToolGrantService;
import com.platform.application.agent.AgentToolGrantService.GrantInput;
import com.platform.application.agent.AgentToolGrantService.ToolSummary;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Thin controller over {@link AgentToolGrantService} — direct CRUD on {@code
 * agent_tool_grants} for a single agent (top-level or subagent, same treatment either way). The
 * write goes through the agent's change path (agent.yaml {@code tools:}): 200 direct commit /
 * gitless, 202 + {@code Location} for a pull request, 409 {@code STALE_BASE}. Nested
 * under {@code /environments/{envId}/agents/{agentId}} to match {@link AgentController}'s and
 * {@link SubagentController}'s URL convention; {@code envId} is accepted as a pass-through path
 * segment for consistency, same as those controllers.
 */
@RestController
public class AgentToolGrantController {

    private final AgentToolGrantService agentToolGrantService;

    public AgentToolGrantController(AgentToolGrantService agentToolGrantService) {
        this.agentToolGrantService = agentToolGrantService;
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/tool-grants")
    public List<ToolSummary> listToolGrants(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return agentToolGrantService.listGrantedTools(agentId);
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/tool-grant-candidates")
    public List<ToolSummary> listToolGrantCandidates(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return agentToolGrantService.listGrantCandidates(agentId);
    }

    /**
     * {@code constraints} is this grant's own {@code agent_tool_grants.constraints} JSONB, passed
     * through verbatim (may be {@code null} for a plain grant) — see {@link ToolSummary}'s javadoc
     * for the shape the query service unpacks it into ({@code descriptionOverride}/{@code
     * paramBindings}).
     */
    public record ToolGrantRequest(UUID toolId, JsonNode constraints) {
    }

    public record ReplaceToolGrantsRequest(List<ToolGrantRequest> grants) {
    }

    @PutMapping("/api/v1/environments/{envId}/agents/{agentId}/tool-grants")
    public ResponseEntity<List<ToolSummary>> replaceToolGrants(
            @PathVariable UUID envId, @PathVariable UUID agentId,
            @RequestBody ReplaceToolGrantsRequest request, Authentication authentication) {
        List<GrantInput> grants = (request.grants() == null ? List.<ToolGrantRequest>of() : request.grants()).stream()
                .map(grant -> new GrantInput(grant.toolId(), grant.constraints()))
                .toList();
        return ChangeProposalResponses.forRelationWrite(agentToolGrantService.replaceGrants(
                agentId, grants, AuthenticatedPrincipals.principalId(authentication)));
    }
}
