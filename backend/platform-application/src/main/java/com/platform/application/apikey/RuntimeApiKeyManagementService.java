package com.platform.application.apikey;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.RuntimeApiKeyEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.RuntimeApiKeyRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read/create/revoke pass-through over {@code runtime_api_keys}, mapping to
 * {@link RuntimeApiKeySummary} - never {@link RuntimeApiKeyEntity} directly - mirroring
 * {@link ApiKeyManagementService}'s split ("this class owns DTO shaping + audit; {@link RuntimeApiKeyService}
 * owns the actual crypto"). Every mutation resolves the owning organization from the project first
 * (root CLAUDE.md's audit NOT NULL gotcha: {@code audit_log.organization_id} is NOT NULL).
 */
@Service
public class RuntimeApiKeyManagementService {

    private final RuntimeApiKeyRepository runtimeApiKeyRepository;
    private final RuntimeApiKeyService runtimeApiKeyService;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public RuntimeApiKeyManagementService(
            RuntimeApiKeyRepository runtimeApiKeyRepository,
            RuntimeApiKeyService runtimeApiKeyService,
            ProjectRepository projectRepository,
            AuditService auditService,
            ObjectMapper objectMapper) {
        this.runtimeApiKeyRepository = runtimeApiKeyRepository;
        this.runtimeApiKeyService = runtimeApiKeyService;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public List<RuntimeApiKeySummary> listByProject(UUID projectId) {
        return runtimeApiKeyRepository.findByProjectId(projectId).stream()
                .map(RuntimeApiKeyManagementService::toSummary)
                .toList();
    }

    /** The newly created key's summary, plus its plaintext secret - shown to the caller exactly
     * once; the plaintext is never returned by any other method in this class. */
    public record IssuedRuntimeApiKey(RuntimeApiKeySummary summary, String plaintextValue) {
    }

    public IssuedRuntimeApiKey create(UUID projectId, String name, String createdByPrincipal) {
        ProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found: " + projectId));

        RuntimeApiKeyService.IssuedKey issued = runtimeApiKeyService.issue(projectId, name);
        RuntimeApiKeySummary summary = runtimeApiKeyRepository.findById(issued.id())
                .map(RuntimeApiKeyManagementService::toSummary)
                .orElseThrow(() -> new IllegalStateException("Newly created runtime API key " + issued.id() + " not found"));

        // Never audits the plaintext secret - only the non-secret summary fields.
        auditService.record(ActorType.USER, createdByPrincipal, "CREATE", "RuntimeApiKey", issued.id(),
                null, objectMapper.valueToTree(summary), null, null,
                project.getOrganizationId(), projectId, null);

        return new IssuedRuntimeApiKey(summary, issued.plaintextValue());
    }

    public Optional<RuntimeApiKeySummary> revoke(UUID projectId, UUID keyId, String revokedByPrincipal) {
        ProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found: " + projectId));

        return runtimeApiKeyService.revoke(projectId, keyId).map(entity -> {
            RuntimeApiKeySummary revoked = toSummary(entity);
            auditService.record(ActorType.USER, revokedByPrincipal, "REVOKE", "RuntimeApiKey", keyId,
                    null, objectMapper.valueToTree(revoked), null, null,
                    project.getOrganizationId(), projectId, null);
            return revoked;
        });
    }

    private static RuntimeApiKeySummary toSummary(RuntimeApiKeyEntity entity) {
        return new RuntimeApiKeySummary(
                entity.getId(),
                entity.getProjectId(),
                entity.getName(),
                entity.getKeyPrefix(),
                entity.getCreatedAt(),
                entity.getRevokedAt(),
                entity.getLastUsedAt());
    }
}
