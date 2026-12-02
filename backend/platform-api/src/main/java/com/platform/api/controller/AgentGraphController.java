package com.platform.api.controller;

import com.platform.application.agent.AgentGraphQueryService;
import com.platform.application.agent.AgentGraphQueryService.AgentGraph;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Serves the static node/edge data the "x-ray" view lays nodes out from (agent, its granted
 * tools, linked knowledge bases, and delegatable subagents) — see
 * {@link AgentGraphQueryService}. {@code envId} is accepted only to match {@link AgentController}'s
 * URL convention (an agent's grants/edges aren't themselves environment-scoped beyond the agent
 * already being one).
 */
@RestController
public class AgentGraphController {

    private final AgentGraphQueryService agentGraphQueryService;

    public AgentGraphController(AgentGraphQueryService agentGraphQueryService) {
        this.agentGraphQueryService = agentGraphQueryService;
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/graph")
    public AgentGraph graph(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return agentGraphQueryService.getGraph(agentId);
    }
}
