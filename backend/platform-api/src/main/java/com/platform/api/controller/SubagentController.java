package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.agent.SubagentEdgeService;
import com.platform.application.agent.SubagentEdgeService.AgentSummary;
import com.platform.application.agent.SubagentEdgeService.SubagentEdgeView;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Thin controller over {@link SubagentEdgeService} for managing the subagent delegation
 * hierarchy (which agent can delegate to which other agent, and whether it can see the result).
 * Nested under {@code /environments/{envId}/agents/{agentId}} to match {@link AgentController}'s
 * URL convention; {@code envId} is not needed by the edge query itself (an edge doesn't carry an
 * environment) and is accepted here as a pass-through path segment for consistency.
 */
@RestController
public class SubagentController {

    private final SubagentEdgeService subagentEdgeService;

    public SubagentController(SubagentEdgeService subagentEdgeService) {
        this.subagentEdgeService = subagentEdgeService;
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/subagents")
    public List<SubagentEdgeView> listSubagents(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return subagentEdgeService.listChildren(agentId);
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/subagent-candidates")
    public List<AgentSummary> listSubagentCandidates(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return subagentEdgeService.listCandidates(envId, agentId);
    }

    /** {@code mode}: {@code DELEGATE} | {@code TRANSFER}; omitted keeps the edge's current mode. */
    public record SubagentEdgeRequest(
            boolean canDelegate, boolean canReadOutput, boolean isVisible,
            String entryCondition, String exitCondition, String mode) {
    }

    @PutMapping("/api/v1/environments/{envId}/agents/{agentId}/subagents/{childAgentId}")
    public ResponseEntity<SubagentEdgeView> upsertSubagent(
            @PathVariable UUID envId, @PathVariable UUID agentId, @PathVariable UUID childAgentId,
            @RequestBody SubagentEdgeRequest request, Authentication authentication) {
        return ChangeProposalResponses.forRelationWrite(subagentEdgeService.upsertEdge(
                agentId, childAgentId, request.canDelegate(), request.canReadOutput(), request.isVisible(),
                request.entryCondition(), request.exitCondition(), request.mode(),
                AuthenticatedPrincipals.principalId(authentication)));
    }

    @DeleteMapping("/api/v1/environments/{envId}/agents/{agentId}/subagents/{childAgentId}")
    public ResponseEntity<Void> removeSubagent(
            @PathVariable UUID envId, @PathVariable UUID agentId, @PathVariable UUID childAgentId,
            Authentication authentication) {
        return ChangeProposalResponses.forRelationWrite(
                subagentEdgeService.removeEdge(agentId, childAgentId, AuthenticatedPrincipals.principalId(authentication)));
    }
}
