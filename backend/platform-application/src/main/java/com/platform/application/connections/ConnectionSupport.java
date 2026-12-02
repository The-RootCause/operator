package com.platform.application.connections;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.audit.AuditService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.function.Predicate;

/** Small helpers shared by the reranker and vector database connection services. */
@Component
public class ConnectionSupport {

    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final CredentialRefResolver credentials;

    public ConnectionSupport(ProjectRepository projectRepository, AuditService auditService, CredentialRefResolver credentials) {
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.credentials = credentials;
    }

    public ProjectEntity requireProject(UUID projectId) {
        return projectRepository.findById(projectId).orElseThrow(() -> new NoSuchElementException("Project not found: " + projectId));
    }

    /** Slug from {@code name}, made unique in the project by appending -2, -3, ... */
    public static String uniqueSlug(String name, Predicate<String> taken) {
        String base = name == null ? "" : name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (base.isEmpty()) {
            base = "connection";
        }
        if (base.length() > 56) {
            base = base.substring(0, 56);
        }
        String slug = base;
        for (int i = 2; taken.test(slug); i++) {
            slug = base + "-" + i;
        }
        return slug;
    }

    /** Accepts environment ids or names ("staging"); returns ids. Unknown → 400. */
    public List<UUID> resolveEnvironmentRefs(UUID projectId, Collection<String> refs) {
        List<UUID> out = new ArrayList<>();
        if (refs == null) {
            return out;
        }
        List<EnvironmentEntity> envs = credentials.environments(projectId);
        for (String ref : refs) {
            EnvironmentEntity match = envs.stream()
                    .filter(e -> e.getId().toString().equals(ref) || e.getName().equalsIgnoreCase(ref) || e.getBranchName().equalsIgnoreCase(ref))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown environment '" + ref + "' in this project"));
            out.add(match.getId());
        }
        return out;
    }

    public void audit(String actor, String action, String entityType, UUID entityId, JsonNode before, JsonNode after, UUID projectId) {
        ProjectEntity project = requireProject(projectId);
        auditService.record(ActorType.USER, actor, action, entityType, entityId, before, after, null, null,
                project.getOrganizationId(), project.getId(), null);
    }

    /** Saves a pasted credential into the chosen environments (all environments when none chosen). */
    public void storePastedSecret(UUID projectId, String credentialRef, String secretValue, Collection<UUID> environmentIds, String actor) {
        if (secretValue == null || secretValue.isBlank()) {
            return;
        }
        Collection<UUID> targets = environmentIds == null || environmentIds.isEmpty()
                ? credentials.environments(projectId).stream().map(EnvironmentEntity::getId).toList()
                : environmentIds;
        credentials.storeSecret(projectId, credentialRef, secretValue, targets, actor);
    }

    /** A pasted value applies in an environment if it will be saved there (no explicit list = everywhere). */
    public static boolean pastedAppliesTo(UUID environmentId, String secretValue, Collection<UUID> secretEnvironmentIds) {
        return secretValue != null && !secretValue.isBlank()
                && (secretEnvironmentIds == null || secretEnvironmentIds.isEmpty() || secretEnvironmentIds.contains(environmentId));
    }
}
