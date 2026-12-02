package com.platform.application.handoff;

import com.platform.application.agent.RelationWriteResult;
import com.platform.application.audit.AuditService;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * The per-agent "Allow human handoff" toggle ({@code agents.allow_human_handoff}). Part of agent.yaml
 * ({@code allow_human_handoff:}), so a write goes through the agent's change path like the other
 * relations ({@code AgentRelationsWriter#proposeAgentRelationsChange}): a commit or pull request
 * in a git project, a direct write when gitless.
 */
@Service
public class HumanHandoffAgentSettingsService {

    /** {@code integrationEnabled}: whether the project currently has an enabled integration (UI hint). */
    public record AgentHandoffSettings(UUID agentId, boolean allowHumanHandoff, boolean integrationEnabled) {
    }

    private final AgentRepository agentRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final HandoffIntegrationService integrations;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final GitChangeProposalService changeProposals;

    public HumanHandoffAgentSettingsService(AgentRepository agentRepository, EnvironmentRepository environmentRepository,
                                            ProjectRepository projectRepository, HandoffIntegrationService integrations,
                                            AuditService auditService, ObjectMapper objectMapper,
                                            GitChangeProposalService changeProposals) {
        this.changeProposals = changeProposals;
        this.agentRepository = agentRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.integrations = integrations;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public AgentHandoffSettings get(UUID environmentId, UUID agentId) {
        AgentEntity agent = requireAgent(environmentId, agentId);
        return new AgentHandoffSettings(agentId, agent.isAllowHumanHandoff(),
                integrations.enabledFor(projectId(environmentId)).isPresent());
    }

    public RelationWriteResult<AgentHandoffSettings> set(
            UUID environmentId, UUID agentId, boolean allow, String actor) {
        AgentEntity agent = requireAgent(environmentId, agentId);
        boolean before = agent.isAllowHumanHandoff();
        var current = changeProposals.currentRelations(environmentId, agentId);
        var change = changeProposals.proposeAgentRelationsChange(environmentId, agentId,
                current.withAllowHumanHandoff(allow), actor);
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
        ProjectEntity project = projectRepository.findById(environment.getProjectId())
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + environment.getProjectId()));
        auditService.record(ActorType.USER, actor, "agent.handoff_settings.update", "agent", agentId,
                objectMapper.valueToTree(Map.of("allowHumanHandoff", before)),
                objectMapper.valueToTree(Map.of("allowHumanHandoff", allow)), null, null,
                project.getOrganizationId(), project.getId(), environmentId);
        return new RelationWriteResult<>(
                new AgentHandoffSettings(agentId, allow, integrations.enabledFor(project.getId()).isPresent()), change);
    }

    private AgentEntity requireAgent(UUID environmentId, UUID agentId) {
        return agentRepository.findById(agentId)
                .filter(a -> a.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + agentId));
    }

    private UUID projectId(UUID environmentId) {
        return environmentRepository.findById(environmentId).map(EnvironmentEntity::getProjectId).orElse(null);
    }
}
