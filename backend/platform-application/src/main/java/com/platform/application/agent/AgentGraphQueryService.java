package com.platform.application.agent;

import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-side service for the "x-ray" node-graph view: an agent's static set of edges — granted
 * tools, linked knowledge bases, delegatable subagents — the same edges
 * {@code AgentAuthorizationService}/{@code AgentAssemblerImpl} resolve at chat-assembly time, just
 * shaped for rendering rather than for building a live {@code AiServices} instance.
 */
@Service
public class AgentGraphQueryService {

    private final AgentRepository agentRepository;
    private final AgentToolGrantRepository agentToolGrantRepository;
    private final ToolRepository toolRepository;
    private final AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final AgentSubagentEdgeRepository agentSubagentEdgeRepository;

    public AgentGraphQueryService(
            AgentRepository agentRepository,
            AgentToolGrantRepository agentToolGrantRepository,
            ToolRepository toolRepository,
            AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository,
            KnowledgeBaseRepository knowledgeBaseRepository,
            AgentSubagentEdgeRepository agentSubagentEdgeRepository) {
        this.agentRepository = agentRepository;
        this.agentToolGrantRepository = agentToolGrantRepository;
        this.toolRepository = toolRepository;
        this.agentKnowledgeBaseLinkRepository = agentKnowledgeBaseLinkRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.agentSubagentEdgeRepository = agentSubagentEdgeRepository;
    }

    public record AgentNode(UUID id, String slug, String name) {
    }

    public record ToolNode(UUID id, String slug, String description, String kind) {
    }

    public record KnowledgeBaseNode(UUID id, String slug) {
    }

    /**
     * One subagent edge. {@code mode} is the edge's routing mode, {@code DELEGATE} (a tool call that
     * returns the child's output) or {@code TRANSFER} (the child takes over the conversation).
     */
    public record SubagentNode(
            UUID id, String slug, String name, String mode, boolean canDelegate, boolean canReadOutput,
            boolean isVisible, String entryCondition, String exitCondition) {
    }

    public record AgentGraph(
            AgentNode agent, List<ToolNode> tools, List<KnowledgeBaseNode> knowledgeBases, List<SubagentNode> subagents) {
    }

    public AgentGraph getGraph(UUID agentId) {
        AgentEntity agent = agentRepository.findById(agentId)
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + agentId));

        List<ToolNode> tools = agentToolGrantRepository.findById_AgentId(agentId).stream()
                .map(grant -> toolRepository.findById(grant.getId().getToolId()))
                .flatMap(Optional::stream)
                .map(tool -> new ToolNode(tool.getId(), tool.getSlug(), tool.getDescription(), tool.getKind().name()))
                .toList();

        List<KnowledgeBaseNode> knowledgeBases = agentKnowledgeBaseLinkRepository.findById_AgentId(agentId).stream()
                .map(link -> knowledgeBaseRepository.findById(link.getId().getKnowledgeBaseId()))
                .flatMap(Optional::stream)
                .map(kb -> new KnowledgeBaseNode(kb.getId(), kb.getSlug()))
                .toList();

        List<SubagentNode> subagents = agentSubagentEdgeRepository.findById_ParentAgentId(agentId).stream()
                .map(edge -> agentRepository.findById(edge.getId().getChildAgentId())
                        .map(child -> new SubagentNode(
                                child.getId(), child.getSlug(), child.getName(),
                                edge.getMode() == null ? "DELEGATE" : edge.getMode(),
                                edge.isCanDelegate(), edge.isCanReadOutput(), edge.isVisible(),
                                edge.getEntryCondition(), edge.getExitCondition()))
                        .orElse(null))
                .filter(Objects::nonNull)
                .toList();

        return new AgentGraph(new AgentNode(agent.getId(), agent.getSlug(), agent.getName()), tools, knowledgeBases, subagents);
    }
}
