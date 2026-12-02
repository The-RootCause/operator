package com.platform.application.authz;

import com.platform.domain.Agent;
import com.platform.domain.SubagentEdge;
import com.platform.domain.SubagentEdgeMode;
import com.platform.langchain4j.assembly.DelegatableChild;
import com.platform.langchain4j.guard.ToolAccessContext;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.mapper.AgentMapper;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Resolves an agent's access-control state — granted tool ids and delegable children — from the
 * normalized {@code agent_tool_grants}/{@code agent_subagent_edges} tables, into the exact shapes
 * {@code platform-langchain4j}'s {@link com.platform.langchain4j.assembly.AgentAssembler} expects.
 */
@Service
public class AgentAuthorizationService {

    private final AgentToolGrantRepository agentToolGrantRepository;
    private final AgentSubagentEdgeRepository agentSubagentEdgeRepository;
    private final AgentRepository agentRepository;
    private final AgentMapper agentMapper;

    public AgentAuthorizationService(
            AgentToolGrantRepository agentToolGrantRepository,
            AgentSubagentEdgeRepository agentSubagentEdgeRepository,
            AgentRepository agentRepository,
            AgentMapper agentMapper) {
        this.agentToolGrantRepository = agentToolGrantRepository;
        this.agentSubagentEdgeRepository = agentSubagentEdgeRepository;
        this.agentRepository = agentRepository;
        this.agentMapper = agentMapper;
    }

    /** The set of tool ids granted to {@code agentId}, wrapped as {@link ToolAccessContext}. */
    public ToolAccessContext toolAccessContextFor(UUID agentId) {
        Set<UUID> grantedToolIds = agentToolGrantRepository.findById_AgentId(agentId).stream()
                .map(grant -> grant.getId().getToolId())
                .collect(Collectors.toUnmodifiableSet());
        return new ToolAccessContext(agentId, grantedToolIds);
    }

    /** Granted tool ids for {@code agentId} (used to filter which {@code Tool} rows to load). */
    public Set<UUID> grantedToolIds(UUID agentId) {
        return agentToolGrantRepository.findById_AgentId(agentId).stream()
                .map(grant -> grant.getId().getToolId())
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Child agents this agent may expose as delegation tools, each paired with its
     * {@link SubagentEdge}. Includes edges regardless of {@code isVisible}/{@code canDelegate} —
     * {@code AgentAssemblerImpl} is responsible for filtering those out when building tool specs;
     * this method's job is just resolving what edges/children exist.
     */
    public List<DelegatableChild> delegatableChildrenFor(UUID agentId) {
        List<AgentSubagentEdgeEntity> edges = agentSubagentEdgeRepository.findById_ParentAgentId(agentId);
        return edges.stream()
                .map(this::toDelegatableChild)
                .filter(Objects::nonNull)
                .toList();
    }

    private DelegatableChild toDelegatableChild(AgentSubagentEdgeEntity edgeEntity) {
        UUID childAgentId = edgeEntity.getId().getChildAgentId();
        AgentEntity childEntity = agentRepository.findById(childAgentId).orElse(null);
        if (childEntity == null) {
            return null;
        }
        Agent childAgent = agentMapper.toDomain(childEntity);
        SubagentEdge edge = new SubagentEdge(
                edgeEntity.getId().getParentAgentId(),
                edgeEntity.getId().getChildAgentId(),
                edgeEntity.isCanDelegate(),
                edgeEntity.isCanReadOutput(),
                edgeEntity.isVisible(),
                edgeEntity.getEntryCondition(),
                edgeEntity.getExitCondition(),
                "TRANSFER".equals(edgeEntity.getMode()) ? SubagentEdgeMode.TRANSFER
                        : SubagentEdgeMode.DELEGATE);
        return new DelegatableChild(childAgent, edge);
    }
}
