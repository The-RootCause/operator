package com.platform.application.environment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Marks an environment protected or open ({@code environments.protected}). A protected
 * environment of a git-backed project gets UI edits as pull/merge requests; a protected gitless
 * environment refuses UI edits (409 {@code ENVIRONMENT_PROTECTED}) and only changes by a merge
 * (see {@code GitRefs.protectedWrites}, docs/gitless.md). Audited as {@code environment.protection.changed}.
 */
@Service
public class EnvironmentProtectionService {

    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public EnvironmentProtectionService(EnvironmentRepository environmentRepository, ProjectRepository projectRepository,
                                        AuditService auditService, ObjectMapper objectMapper) {
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** @throws NoSuchElementException for an unknown environment */
    @Transactional
    public EnvironmentSummary setProtected(UUID environmentId, boolean isProtected, String actorPrincipalId) {
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
        boolean before = environment.isProtected();
        if (before == isProtected) {
            return EnvironmentService.toSummary(environment);
        }
        ProjectEntity project = projectRepository.findById(environment.getProjectId())
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + environment.getProjectId()));
        environment.setProtected(isProtected);
        EnvironmentEntity saved = environmentRepository.save(environment);
        auditService.record(ActorType.USER, actorPrincipalId, "environment.protection.changed", "Environment", environmentId,
                objectMapper.valueToTree(Map.of("isProtected", before)),
                objectMapper.valueToTree(Map.of("isProtected", isProtected)),
                null, null, project.getOrganizationId(), project.getId(), environmentId);
        return EnvironmentService.toSummary(saved);
    }
}
