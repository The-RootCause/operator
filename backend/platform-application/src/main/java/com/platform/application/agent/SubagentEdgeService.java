package com.platform.application.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeId;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.ParsedAgent;
import com.platform.sync.ParsedSubagentRef;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read/write service over {@code agent_subagent_edges}, joined with {@code agents} for
 * human-readable names/slugs. Mirrors {@link AgentQueryService}'s thin pass-through style.
 */
@Service
public class SubagentEdgeService {

    private final AgentSubagentEdgeRepository edgeRepository;
    private final AgentRepository agentRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final GitChangeProposalService changeProposals;

    public SubagentEdgeService(
            AgentSubagentEdgeRepository edgeRepository, AgentRepository agentRepository,
            EnvironmentRepository environmentRepository, ProjectRepository projectRepository,
            AuditService auditService, ObjectMapper objectMapper,
            GitChangeProposalService changeProposals) {
        this.changeProposals = changeProposals;
        this.edgeRepository = edgeRepository;
        this.agentRepository = agentRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** {@code audit_log.organization_id} is NOT NULL; resolves it (and projectId/envId) from the parent agent's environment. Returns {@code [orgId, projectId, envId]}, all null if unresolvable. */
    private UUID[] resolveAuditScope(UUID parentAgentId) {
        UUID environmentId = agentRepository.findById(parentAgentId).map(AgentEntity::getEnvironmentId).orElse(null);
        if (environmentId == null) {
            return new UUID[] {null, null, null};
        }
        return environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .flatMap(projectRepository::findById)
                .map(project -> new UUID[] {project.getOrganizationId(), project.getId(), environmentId})
                .orElse(new UUID[] {null, null, environmentId});
    }

    /** {@code mode} is {@code DELEGATE} or {@code TRANSFER} (docs/agent-routing.md). */
    public record SubagentEdgeView(
            UUID childAgentId, String childName, String childSlug,
            boolean canDelegate, boolean canReadOutput, boolean isVisible,
            String entryCondition, String exitCondition, String mode) {
    }

    public record AgentSummary(UUID id, String name, String slug) {
    }

    public List<SubagentEdgeView> listChildren(UUID parentAgentId) {
        List<AgentSubagentEdgeEntity> edges = edgeRepository.findById_ParentAgentId(parentAgentId);
        if (edges.isEmpty()) {
            return List.of();
        }
        Map<UUID, AgentEntity> childrenById = agentRepository.findAllById(
                        edges.stream().map(edge -> edge.getId().getChildAgentId()).toList())
                .stream()
                .collect(Collectors.toMap(AgentEntity::getId, agent -> agent));
        return edges.stream()
                .map(edge -> {
                    AgentEntity child = childrenById.get(edge.getId().getChildAgentId());
                    return new SubagentEdgeView(
                            edge.getId().getChildAgentId(),
                            child != null ? child.getName() : null,
                            child != null ? child.getSlug() : null,
                            edge.isCanDelegate(),
                            edge.isCanReadOutput(),
                            edge.isVisible(),
                            edge.getEntryCondition(),
                            edge.getExitCondition(),
                            edge.getMode());
                })
                .toList();
    }

    public List<AgentSummary> listCandidates(UUID environmentId, UUID excludeAgentId) {
        Set<UUID> existingChildIds = edgeRepository.findById_ParentAgentId(excludeAgentId).stream()
                .map(edge -> edge.getId().getChildAgentId())
                .collect(Collectors.toSet());
        return agentRepository.findByEnvironmentId(environmentId).stream()
                .filter(agent -> !agent.getId().equals(excludeAgentId))
                .filter(agent -> !existingChildIds.contains(agent.getId()))
                .map(agent -> new AgentSummary(agent.getId(), agent.getName(), agent.getSlug()))
                .toList();
    }

    public RelationWriteResult<SubagentEdgeView> upsertEdge(
            UUID parentAgentId, UUID childAgentId, boolean canDelegate, boolean canReadOutput, boolean isVisible,
            String entryCondition, String exitCondition, String actorPrincipal) {
        return upsertEdge(parentAgentId, childAgentId, canDelegate, canReadOutput, isVisible, entryCondition,
                exitCondition, null, actorPrincipal);
    }

    /**
     * {@code mode}: {@code DELEGATE} / {@code TRANSFER} (case-insensitive); {@code null} keeps the existing
     * edge's mode ({@code DELEGATE} for a new edge). Anything else is a 400 on {@code mode}.
     */
    public RelationWriteResult<SubagentEdgeView> upsertEdge(
            UUID parentAgentId, UUID childAgentId, boolean canDelegate, boolean canReadOutput, boolean isVisible,
            String entryCondition, String exitCondition, String mode, String actorPrincipal) {
        if (parentAgentId.equals(childAgentId)) {
            throw new IllegalArgumentException("An agent cannot delegate to itself");
        }
        AgentEntity parent = agentRepository.findById(parentAgentId)
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + parentAgentId));
        AgentEntity child = agentRepository.findById(childAgentId)
                .filter(c -> c.getEnvironmentId().equals(parent.getEnvironmentId()))
                .orElseThrow(() -> new IllegalArgumentException("Child agent not found in the parent's environment: " + childAgentId));
        AgentSubagentEdgeId edgeId = new AgentSubagentEdgeId(parentAgentId, childAgentId);
        String resolvedMode = resolveMode(mode,
                edgeRepository.findById(edgeId).map(AgentSubagentEdgeEntity::getMode).orElse("DELEGATE"));

        // Written through the agent's change path (agent.yaml `subagents:` in git, rows when gitless).
        var current = changeProposals.currentRelations(parent.getEnvironmentId(), parentAgentId);
        Map<String, Map<String, Object>> subagents = new TreeMap<>(current.subagents());
        subagents.put(child.getSlug(), ParsedAgent.subagentEntry(new ParsedSubagentRef(
                child.getSlug(), canDelegate, canReadOutput, isVisible, resolvedMode, entryCondition, exitCondition)));
        var change = changeProposals.proposeAgentRelationsChange(
                parent.getEnvironmentId(), parentAgentId, current.withSubagents(subagents), actorPrincipal);

        SubagentEdgeView view = new SubagentEdgeView(
                childAgentId, child.getName(), child.getSlug(),
                canDelegate, canReadOutput, isVisible, entryCondition, exitCondition, resolvedMode);
        if (!(change instanceof ChangeProposalResult.StaleBase)) {
            UUID[] scope = resolveAuditScope(parentAgentId);
            auditService.record(ActorType.USER, actorPrincipal, "UPSERT", "SubagentEdge", parentAgentId,
                    null, objectMapper.valueToTree(view), null, null, scope[0], scope[1], scope[2]);
        }
        return new RelationWriteResult<>(view, change);
    }

    static String resolveMode(String requested, String current) {
        if (requested == null || requested.isBlank()) {
            return current == null ? "DELEGATE" : current;
        }
        String upper = requested.trim().toUpperCase(Locale.ROOT);
        if (!upper.equals("DELEGATE") && !upper.equals("TRANSFER")) {
            throw new InvalidFieldException("mode", "mode must be DELEGATE or TRANSFER");
        }
        return upper;
    }

    public RelationWriteResult<Void> removeEdge(UUID parentAgentId, UUID childAgentId, String actorPrincipal) {
        UUID[] scope = resolveAuditScope(parentAgentId);
        AgentEntity parent = agentRepository.findById(parentAgentId)
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + parentAgentId));
        String childSlug = agentRepository.findById(childAgentId).map(AgentEntity::getSlug).orElse(null);
        var current = changeProposals.currentRelations(parent.getEnvironmentId(), parentAgentId);
        if (childSlug == null || !current.subagents().containsKey(childSlug)) {
            // Nothing to remove (idempotent, like the plain delete it replaces).
            return new RelationWriteResult<>(null,
                    new ChangeProposalResult.DirectCommit(null, parent.getSourceBlobSha()));
        }
        Map<String, Map<String, Object>> subagents = new TreeMap<>(current.subagents());
        subagents.remove(childSlug);
        var change = changeProposals.proposeAgentRelationsChange(
                parent.getEnvironmentId(), parentAgentId, current.withSubagents(subagents), actorPrincipal);
        if (!(change instanceof ChangeProposalResult.StaleBase)) {
            auditService.record(ActorType.USER, actorPrincipal, "REMOVE", "SubagentEdge", parentAgentId,
                    objectMapper.valueToTree(Map.of("childAgentId", childAgentId)), null, null, null,
                    scope[0], scope[1], scope[2]);
        }
        return new RelationWriteResult<>(null, change);
    }
}
