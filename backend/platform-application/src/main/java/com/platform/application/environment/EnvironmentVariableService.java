package com.platform.application.environment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.application.definition.VariableSchemaDefinitionType;
import com.platform.application.gitwrite.DeclarationChangeService;
import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentVariableEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.EnvironmentVariableRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.definition.VariableSchemaDefinitionKind;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * CRUD over {@code environment_variables} — the human-managed "common variables" a tool's
 * {@code {{vars.*}}} template namespace resolves against. Mirrors {@code ModelConfigQueryService}'s
 * shape (plain directly-editable entity, not git-synced) and {@code ApiKeyManagementService}'s masking
 * discipline ({@link EnvironmentVariableSummary} never carries a secret row's real value).
 *
 * <p><b>Update semantics for {@code value}</b>: since a secret's real value is never returned by
 * {@link #listByEnvironment}/{@link #get}, a frontend "edit" flow can't simply re-submit what it
 * received. {@link #update} therefore treats a {@code null} {@code value} argument as "leave the
 * stored value unchanged" (only {@code key}/{@code isSecret} are updated in that case) — pass a
 * non-null value to actually change it.
 */
@Service
public class EnvironmentVariableService {

    private final EnvironmentVariableRepository environmentVariableRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AesGcmCipher cipher;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    private final DeclarationChangeService declarationChanges;
    private final VariableSchemaDefinitionType schemaType;

    public EnvironmentVariableService(
            EnvironmentVariableRepository environmentVariableRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            AesGcmCipher cipher,
            AuditService auditService,
            ObjectMapper objectMapper,
            DeclarationChangeService declarationChanges,
            VariableSchemaDefinitionType schemaType) {
        this.environmentVariableRepository = environmentVariableRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.cipher = cipher;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.declarationChanges = declarationChanges;
        this.schemaType = schemaType;
    }

    public List<EnvironmentVariableSummary> listByEnvironment(UUID environmentId) {
        return environmentVariableRepository.findByEnvironmentId(environmentId).stream()
                .map(EnvironmentVariableService::toSummary)
                .toList();
    }

    public Optional<EnvironmentVariableSummary> get(UUID environmentId, UUID id) {
        return environmentVariableRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(EnvironmentVariableService::toSummary);
    }

    public EnvironmentVariableSummary create(
            UUID environmentId, String key, String value, boolean isSecret, String actorPrincipal) {
        return create(environmentId, key, value, isSecret, null, null, actorPrincipal);
    }

    /**
     * Declares a variable ({@code variables.yaml}: key, type, secret flag, description — committed,
     * proposed as a pull request, or gitless) and stores its value (Postgres only). A pull request
     * changes nothing yet: the returned summary carries {@code pendingPrUrl} and no id.
     */
    public EnvironmentVariableSummary create(
            UUID environmentId, String key, String value, boolean isSecret, String type, String description,
            String actorPrincipal) {
        if (key == null || key.isBlank()) {
            throw new InvalidFieldException("key", "Key is required.");
        }
        if (environmentVariableRepository.findByEnvironmentIdAndKey(environmentId, key).isPresent()) {
            throw new FieldConflictException("key",
                    "A variable with key \"" + key + "\" already exists in this environment.");
        }
        Instant now = Instant.now();
        EnvironmentVariableEntity entity = EnvironmentVariableEntity.builder()
                .environmentId(environmentId)
                .key(key)
                .value(storedValue(value, isSecret))
                .secret(isSecret)
                .type(VariableSchemaDefinitionKind.normalizeType(type))
                .description(blankToNull(description))
                .createdAt(now)
                .updatedAt(now)
                .build();
        List<EnvironmentVariableEntity> desired = new ArrayList<>(environmentVariableRepository.findByEnvironmentId(environmentId));
        desired.add(entity);
        String pending = proposeSchema(environmentId, desired, "Declare variable " + key, actorPrincipal);
        if (pending != null) {
            return toSummary(entity, pending).withoutId();
        }
        EnvironmentVariableSummary created = toSummary(environmentVariableRepository.save(entity));
        UUID[] orgAndProject = resolveOrgAndProject(environmentId);
        // Never audits the real value for a secret row — toSummary() already masked it.
        auditService.record(ActorType.USER, actorPrincipal, "CREATE", "EnvironmentVariable", created.id(),
                null, objectMapper.valueToTree(created), null, null, orgAndProject[0], orgAndProject[1], environmentId);
        return created;
    }

    public Optional<EnvironmentVariableSummary> update(
            UUID environmentId, UUID id, String key, String value, boolean isSecret, String actorPrincipal) {
        return update(environmentId, id, key, value, isSecret, null, null, actorPrincipal);
    }

    /**
     * Updates a variable. A schema change (key, secret flag, type, description; {@code null}
     * type/description keep the current ones) goes through the {@code variables.yaml} change path
     * first; a value-only change is Postgres only. On a pull request nothing changes yet (the
     * returned summary carries {@code pendingPrUrl}).
     */
    public Optional<EnvironmentVariableSummary> update(
            UUID environmentId, UUID id, String key, String value, boolean isSecret, String type, String description,
            String actorPrincipal) {
        return environmentVariableRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(entity -> {
                    EnvironmentVariableSummary before = toSummary(entity);
                    String nextKey = key == null || key.isBlank() ? entity.getKey() : key;
                    String nextType = type == null ? entity.getType() : VariableSchemaDefinitionKind.normalizeType(type);
                    String nextDescription = description == null ? entity.getDescription() : blankToNull(description);
                    environmentVariableRepository.findByEnvironmentIdAndKey(environmentId, nextKey)
                            .filter(other -> !other.getId().equals(id))
                            .ifPresent(other -> {
                                throw new FieldConflictException("key",
                                        "A variable with key \"" + nextKey + "\" already exists in this environment.");
                            });
                    boolean schemaChanged = !nextKey.equals(entity.getKey()) || entity.isSecret() != isSecret
                            || !Objects.equals(nextType, entity.getType())
                            || !Objects.equals(nextDescription, entity.getDescription());
                    if (schemaChanged) {
                        List<EnvironmentVariableEntity> desired = new ArrayList<>();
                        for (EnvironmentVariableEntity row : environmentVariableRepository.findByEnvironmentId(environmentId)) {
                            desired.add(row.getId().equals(id)
                                    ? EnvironmentVariableEntity.builder().id(id).environmentId(environmentId).key(nextKey)
                                            .secret(isSecret).type(nextType).description(nextDescription).build()
                                    : row);
                        }
                        String pending = proposeSchema(environmentId, desired, "Update variable " + nextKey, actorPrincipal);
                        if (pending != null) {
                            return before.withPendingPrUrl(pending);
                        }
                    }
                    entity.setKey(nextKey);
                    entity.setType(nextType);
                    entity.setDescription(nextDescription);
                    if (value != null) {
                        entity.setValue(storedValue(value, isSecret));
                    } else if (before.isSecret() != isSecret) {
                        // Changing secret-ness without a new value: re-encode the existing value under
                        // the new mode rather than silently leaving a plaintext value flagged secret (or
                        // vice versa) with the wrong storage encoding.
                        entity.setValue(storedValue(resolveDecryptedValue(entity), isSecret));
                    }
                    entity.setSecret(isSecret);
                    entity.setUpdatedAt(Instant.now());
                    EnvironmentVariableSummary after = toSummary(environmentVariableRepository.save(entity));
                    UUID[] orgAndProject = resolveOrgAndProject(environmentId);
                    auditService.record(ActorType.USER, actorPrincipal, "UPDATE", "EnvironmentVariable", id,
                            objectMapper.valueToTree(before), objectMapper.valueToTree(after), null, null,
                            orgAndProject[0], orgAndProject[1], environmentId);
                    return after;
                });
    }

    /**
     * Idempotent: deleting an already-absent (or wrong-environment) id is a no-op, not an error.
     *
     * @return the pull request url when the removal was proposed as a pull request (nothing deleted yet), else null
     */
    public String delete(UUID environmentId, UUID id, String actorPrincipal) {
        Optional<EnvironmentVariableEntity> found = environmentVariableRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId));
        if (found.isEmpty()) {
            return null;
        }
        EnvironmentVariableEntity entity = found.get();
        List<EnvironmentVariableEntity> desired = environmentVariableRepository.findByEnvironmentId(environmentId).stream()
                .filter(row -> !row.getId().equals(id)).toList();
        String pending = proposeSchema(environmentId, desired, "Remove variable " + entity.getKey(), actorPrincipal);
        if (pending != null) {
            return pending;
        }
        EnvironmentVariableSummary before = toSummary(entity);
        environmentVariableRepository.deleteById(id);
        UUID[] orgAndProject = resolveOrgAndProject(environmentId);
        auditService.record(ActorType.USER, actorPrincipal, "DELETE", "EnvironmentVariable", id,
                objectMapper.valueToTree(before), null, null, null,
                orgAndProject[0], orgAndProject[1], environmentId);
        return null;
    }

    /** Proposes {@code variables.yaml} for {@code desired}; the pull request url, or null when it may be applied now. */
    private String proposeSchema(UUID environmentId, List<EnvironmentVariableEntity> desired, String summary, String actor) {
        if (declarationChanges == null || schemaType == null) {
            return null;
        }
        return DeclarationChangeService.pendingPrUrl(
                declarationChanges.propose(environmentId, schemaType.toParsed(desired), summary, actor));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * <b>Internal use only</b> — every {@code environment_variables} row for {@code environmentId},
     * keyed by {@code key}, with {@code is_secret} rows already decrypted to their real plaintext
     * value. Called by {@code com.platform.application.variables.ToolVariablesPortImpl} to resolve
     * the {@code vars} namespace for tool execution — never call this from anything that returns a
     * value to a controller response.
     */
    public Map<String, String> resolveDecryptedValues(UUID environmentId) {
        if (environmentId == null) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (EnvironmentVariableEntity entity : environmentVariableRepository.findByEnvironmentId(environmentId)) {
            result.put(entity.getKey(), resolveDecryptedValue(entity));
        }
        return result;
    }

    /**
     * Like {@link #resolveDecryptedValues} but only the {@code is_secret} rows — used by tool
     * execution to redact resolved secret values out of a tool's result.
     */
    public Map<String, String> resolveDecryptedSecretValues(UUID environmentId) {
        if (environmentId == null) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (EnvironmentVariableEntity entity : environmentVariableRepository.findByEnvironmentId(environmentId)) {
            if (entity.isSecret() && entity.getValue() != null) {
                result.put(entity.getKey(), resolveDecryptedValue(entity));
            }
        }
        return result;
    }

    private String resolveDecryptedValue(EnvironmentVariableEntity entity) {
        if (entity.getValue() == null) {
            return null;
        }
        return entity.isSecret() ? cipher.decryptFromBase64(entity.getValue()) : entity.getValue();
    }

    private String storedValue(String plaintext, boolean isSecret) {
        if (plaintext == null) {
            return null;
        }
        return isSecret ? cipher.encryptToBase64(plaintext) : plaintext;
    }

    /** {@code audit_log.organization_id} is NOT NULL; every environment-scoped mutation must
     * resolve it. Returns {@code [orgId, projectId]}, both null if the environment can't be
     * resolved (shouldn't happen — the controller already 404s first). */
    private UUID[] resolveOrgAndProject(UUID environmentId) {
        if (environmentId == null) {
            return new UUID[] {null, null};
        }
        return environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .flatMap(projectRepository::findById)
                .map(project -> new UUID[] {project.getOrganizationId(), project.getId()})
                .orElse(new UUID[] {null, null});
    }

    private static EnvironmentVariableSummary toSummary(EnvironmentVariableEntity entity) {
        return toSummary(entity, null);
    }

    private static EnvironmentVariableSummary toSummary(EnvironmentVariableEntity entity, String pendingPrUrl) {
        return new EnvironmentVariableSummary(
                entity.getId(),
                entity.getEnvironmentId(),
                entity.getKey(),
                entity.isSecret() ? null : entity.getValue(),
                entity.isSecret(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                // Declared (variables.yaml, or a fork) without a value yet.
                entity.getValue() == null,
                entity.getType() == null ? "string" : entity.getType(),
                entity.getDescription(),
                pendingPrUrl);
    }
}
