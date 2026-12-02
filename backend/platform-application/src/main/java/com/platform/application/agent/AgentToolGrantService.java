package com.platform.application.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read/write service over {@code agent_tool_grants} for a single agent. Writes go through the
 * agent's change path ({@code AgentRelationsWriter#proposeAgentRelationsChange}): grants are
 * part of {@code agent.yaml} ({@code tools:}, slug-keyed with their constraints), committed or
 * proposed as a pull request in a git project, written directly when gitless; a git sync
 * reconciles the table from the file ({@code AgentRelationsService}). Kept
 * agent-agnostic (not subagent-specific) since a given agent's grants are read identically whether
 * it's invoked directly or delegated to as a subagent — see
 * {@code com.platform.application.chat.TurnContextAssembler#assembleAssistant} and
 * {@link AgentAuthorizationService#grantedToolIds}, both of which resolve grants purely from the
 * target agent's own id, with no separate per-delegation-context scoping.
 */
@Service
public class AgentToolGrantService {

    private final AgentToolGrantRepository agentToolGrantRepository;
    private final AgentRepository agentRepository;
    private final ToolRepository toolRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final GitChangeProposalService changeProposals;

    public AgentToolGrantService(
            AgentToolGrantRepository agentToolGrantRepository,
            AgentRepository agentRepository,
            ToolRepository toolRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            AuditService auditService,
            ObjectMapper objectMapper,
            GitChangeProposalService changeProposals) {
        this.changeProposals = changeProposals;
        this.agentToolGrantRepository = agentToolGrantRepository;
        this.agentRepository = agentRepository;
        this.toolRepository = toolRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /**
     * {@code jsonSchema} is the tool's own parameter schema (from {@code ToolEntity}, unchanged by a
     * grant) — surfaced here so the subagent tool-access UI can render a per-parameter binding form
     * without a second round trip to the tools list. {@code descriptionOverride}/{@code
     * paramBindings} are this *grant's* own {@code agent_tool_grants.constraints} JSONB, unpacked for
     * convenience: {@code descriptionOverride} is {@code null} when the grant uses the tool's own
     * {@code description} as-is; {@code paramBindings} is an object keyed by parameter name (each
     * value shaped {@code {"source": "state"|"global"|"agent"|"caller", "key": "..."}}) — never
     * {@code null}, an empty object when unset. Both are always {@code null}/empty for a
     * not-yet-granted candidate (see {@link #listGrantCandidates}), since there is no grant row yet
     * to carry constraints.
     */
    public record ToolSummary(
            UUID id, String slug, String description, String kind,
            JsonNode jsonSchema, String descriptionOverride, JsonNode paramBindings) {
    }

    /** One entry of a full-replace {@link #replaceGrants} call — a tool id plus this grant's own constraints. */
    public record GrantInput(UUID toolId, JsonNode constraints) {
    }

    private AgentEntity requireAgent(UUID agentId) {
        return agentRepository.findById(agentId)
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + agentId));
    }

    /** {@code audit_log.organization_id} is NOT NULL; resolves it (and projectId) from the agent's environment. */
    private UUID[] resolveAuditScope(UUID environmentId) {
        if (environmentId == null) {
            return new UUID[] {null, null, null};
        }
        return environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .flatMap(projectRepository::findById)
                .map(project -> new UUID[] {project.getOrganizationId(), project.getId(), environmentId})
                .orElse(new UUID[] {null, null, environmentId});
    }

    private ToolSummary toSummary(ToolEntity tool) {
        return toSummary(tool, null);
    }

    private ToolSummary toSummary(ToolEntity tool, JsonNode constraints) {
        String descriptionOverride = constraints != null && constraints.hasNonNull("descriptionOverride")
                ? constraints.get("descriptionOverride").asText(null)
                : null;
        JsonNode paramBindings = constraints != null && constraints.hasNonNull("paramBindings")
                ? constraints.get("paramBindings")
                : objectMapper.createObjectNode();
        return new ToolSummary(
                tool.getId(), tool.getSlug(), tool.getDescription(), tool.getKind().name(),
                tool.getJsonSchema(), descriptionOverride, paramBindings);
    }

    /** The tools currently granted to {@code agentId}, each with its own grant's constraints unpacked. */
    public List<ToolSummary> listGrantedTools(UUID agentId) {
        requireAgent(agentId);
        List<AgentToolGrantEntity> grants = agentToolGrantRepository.findById_AgentId(agentId);
        if (grants.isEmpty()) {
            return List.of();
        }
        // Plain HashMap, not Collectors.toMap(...) — a grant's `constraints` is legitimately null for
        // a plain grant that has never had an override set, and Collectors.toMap's default merge-based
        // implementation throws NullPointerException on a null value (Map.merge's own contract).
        Map<UUID, JsonNode> constraintsByToolId = new HashMap<>();
        grants.forEach(grant -> constraintsByToolId.put(grant.getId().getToolId(), grant.getConstraints()));
        Map<UUID, ToolEntity> toolsById = toolRepository.findAllById(constraintsByToolId.keySet()).stream()
                .collect(Collectors.toMap(ToolEntity::getId, tool -> tool));
        return constraintsByToolId.entrySet().stream()
                .filter(entry -> toolsById.containsKey(entry.getKey()))
                .map(entry -> toSummary(toolsById.get(entry.getKey()), entry.getValue()))
                .toList();
    }

    /** Tools in {@code agentId}'s own environment not yet granted to it — addable candidates. */
    public List<ToolSummary> listGrantCandidates(UUID agentId) {
        AgentEntity agent = requireAgent(agentId);
        Set<UUID> grantedToolIds = agentToolGrantRepository.findById_AgentId(agentId).stream()
                .map(grant -> grant.getId().getToolId())
                .collect(Collectors.toSet());
        return toolRepository.findByEnvironmentId(agent.getEnvironmentId()).stream()
                .filter(tool -> !grantedToolIds.contains(tool.getId()))
                .map(this::toSummary)
                .toList();
    }

    /**
     * Replaces {@code agentId}'s full set of granted tools with exactly the tools named in {@code
     * grants} — removing any grant not present, adding any not already present, and overwriting the
     * {@code constraints} of every grant that IS present with whatever {@code grants} says (so
     * editing one tool's description override/param bindings means resubmitting the full desired
     * grant list, constraints included — matches how the frontend's tool-access editor already
     * submits its whole desired state on save, same as the pre-existing plain-id version of this
     * method did for membership alone).
     */
    @Transactional
    public RelationWriteResult<List<ToolSummary>> replaceGrants(
            UUID agentId, List<GrantInput> grants, String actorPrincipal) {
        AgentEntity agent = requireAgent(agentId);
        List<GrantInput> requested = grants == null ? List.of() : grants;
        Set<UUID> requestedToolIds = requested.stream().map(GrantInput::toolId).collect(Collectors.toSet());
        List<ToolEntity> tools = toolRepository.findAllById(requestedToolIds);
        if (tools.size() != requestedToolIds.size()) {
            throw new IllegalArgumentException("One or more tool ids do not exist: " + requestedToolIds);
        }
        boolean sameEnvironment = tools.stream().allMatch(tool -> tool.getEnvironmentId().equals(agent.getEnvironmentId()));
        if (!sameEnvironment) {
            throw new IllegalArgumentException("Tools must belong to the same environment as the agent");
        }
        Map<UUID, ToolEntity> toolsById = tools.stream().collect(Collectors.toMap(ToolEntity::getId, tool -> tool));

        // Written through the agent's change path (agent.yaml `tools:` in git, rows when gitless).
        Map<String, Map<String, Object>> desired = new TreeMap<>();
        for (GrantInput grant : requested) {
            Map<String, Object> constraints = grant.constraints() == null || !grant.constraints().isObject()
                    ? new LinkedHashMap<>()
                    : objectMapper.convertValue(grant.constraints(), LinkedHashMap.class);
            desired.put(toolsById.get(grant.toolId()).getSlug(), constraints);
        }
        var current = changeProposals.currentRelations(agent.getEnvironmentId(), agentId);
        var change = changeProposals.proposeAgentRelationsChange(
                agent.getEnvironmentId(), agentId, current.withTools(desired), actorPrincipal);

        List<ToolSummary> result = requested.stream()
                .map(grant -> toSummary(toolsById.get(grant.toolId()), grant.constraints()))
                .toList();
        if (!(change instanceof ChangeProposalResult.StaleBase)) {
            UUID[] scope = resolveAuditScope(agent.getEnvironmentId());
            auditService.record(ActorType.USER, actorPrincipal, "REPLACE", "AgentToolGrants", agentId,
                    null, objectMapper.valueToTree(Map.of("toolIds", requestedToolIds)), null, null,
                    scope[0], scope[1], scope[2]);
        }
        return new RelationWriteResult<>(result, change);
    }
}
