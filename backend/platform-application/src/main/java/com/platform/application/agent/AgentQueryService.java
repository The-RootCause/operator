package com.platform.application.agent;

import com.platform.domain.Agent;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.mapper.AgentMapper;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read pass-through over {@code agents}, returning the {@code platform-domain} record, with
 * {@link Agent#parentAgentId()} derived from {@code agent_subagent_edges} (the only place subagent
 * relationships live; the never-written {@code agents.parent_agent_id} column was dropped in V13_4).
 *
 * <p>The edges schema technically allows one child to have more than one parent (no unique
 * constraint on {@code child_agent_id} alone — a deliberate design choice elsewhere in this
 * codebase, letting a subagent be shared/reused), but {@link Agent#parentAgentId()} is a single
 * value. When more than one edge names this agent as a child, the first one found wins (order not
 * otherwise guaranteed) — an acceptable simplification for a "which agent is this nested under"
 * display hint; nothing in this codebase's actual delegation runtime reads this field at all
 * (delegation is resolved purely from the edges table, per-parent, by {@code
 * AgentAuthorizationService}/{@code AgentAssemblerImpl}), so this derivation only affects display.
 */
@Service
public class AgentQueryService {

    private final AgentRepository agentRepository;
    private final AgentMapper agentMapper;
    private final AgentSubagentEdgeRepository agentSubagentEdgeRepository;
    private final ConversationRepository conversationRepository;

    public AgentQueryService(
            AgentRepository agentRepository, AgentMapper agentMapper, AgentSubagentEdgeRepository agentSubagentEdgeRepository,
            ConversationRepository conversationRepository) {
        this.agentRepository = agentRepository;
        this.agentMapper = agentMapper;
        this.agentSubagentEdgeRepository = agentSubagentEdgeRepository;
        this.conversationRepository = conversationRepository;
    }

    public List<Agent> listByEnvironment(UUID environmentId) {
        List<AgentEntity> entities = agentRepository.findByEnvironmentId(environmentId);
        Map<UUID, UUID> parentByChildId = agentSubagentEdgeRepository
                .findById_ChildAgentIdIn(entities.stream().map(AgentEntity::getId).toList())
                .stream()
                .collect(Collectors.toMap(
                        edge -> edge.getId().getChildAgentId(),
                        edge -> edge.getId().getParentAgentId(),
                        (first, second) -> first));
        return entities.stream().map(entity -> withRealParent(entity, parentByChildId.get(entity.getId()))).toList();
    }

    public Optional<Agent> get(UUID environmentId, UUID agentId) {
        return agentRepository.findById(agentId)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(entity -> withRealParent(entity, resolveParentId(agentId)));
    }

    /**
     * The precheck an agent-delete confirm dialog calls before committing: how many conversations
     * (and, transitively, their {@code conversation_messages}/{@code agent_execution_traces}/
     * {@code conversation_state} rows) would be cascade-deleted along with this agent — see
     * {@code AgentDefinitionWriter.deleteAgent}'s javadoc for the full cascade rationale. Doesn't
     * validate the agent exists/belongs to the environment itself; callers (e.g.
     * {@code AgentController}) are expected to resolve/validate the agent via {@link #get} first and
     * treat a missing agent as 404 before ever calling this.
     */
    public long countAgentConversations(UUID agentId) {
        return conversationRepository.countByAgentId(agentId);
    }

    private UUID resolveParentId(UUID childAgentId) {
        return agentSubagentEdgeRepository.findById_ChildAgentId(childAgentId).stream()
                .findFirst()
                .map(AgentSubagentEdgeEntity::getId)
                .map(id -> id.getParentAgentId())
                .orElse(null);
    }

    private Agent withRealParent(AgentEntity entity, UUID realParentAgentId) {
        Agent mapped = agentMapper.toDomain(entity);
        return new Agent(
                mapped.id(), mapped.environmentId(), mapped.slug(), mapped.filePath(), mapped.name(),
                mapped.description(), mapped.instructionsText(), mapped.sharedInstructionsText(),
                mapped.guardrailsText(), mapped.modelConfigId(), realParentAgentId, mapped.spec(), mapped.runtime(),
                mapped.sourceCommitSha(), mapped.sourceBlobSha(), mapped.syncStatus(),
                mapped.createdAt(), mapped.updatedAt(), mapped.pendingPrUrl());
    }
}
