package com.platform.application.environment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.definition.StateVariablesDefinitionType;
import com.platform.application.gitwrite.DeclarationChangeService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.StateVariableDeclarationEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.StateVariableDeclarationRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * CRUD over {@code state_variable_declarations} — the declarative registry for the
 * {@code {{state.*}}} template namespace: what state keys an environment expects, their type,
 * description, and an optional default value. Mirrors {@link EnvironmentVariableService}'s
 * shape (plain directly-editable entity, not git-synced) for the sibling {@code vars} namespace.
 *
 * <p><b>Deliberately distinct from {@code conversation_state}</b> (backed by
 * {@code ConversationStateRepository}): that table is the per-conversation runtime store a
 * JAVASCRIPT tool's {@code state.set} writes to, mutable and conversation-scoped. This table is
 * environment-scoped metadata describing what state a conversation is expected to carry —
 * independent of any single conversation — consulted once, at conversation creation time, by
 * {@code ChatExecutionService.startConversation} to seed each declared default into a brand-new
 * conversation's {@code conversation_state} rows (never re-applied afterward, so it never clobbers
 * state a running conversation has already set for itself).
 */
@Service
public class StateVariableService {

    /** Mirrors JSON Schema primitive types, for consistency with how a tool's {@code input}
     * params are typed. */
    private static final Set<String> VALID_TYPES = Set.of("STRING", "NUMBER", "BOOLEAN", "OBJECT", "ARRAY");

    private final StateVariableDeclarationRepository stateVariableDeclarationRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final DeclarationChangeService declarationChanges;
    private final StateVariablesDefinitionType declarationType;

    public StateVariableService(
            StateVariableDeclarationRepository stateVariableDeclarationRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            AuditService auditService,
            ObjectMapper objectMapper,
            DeclarationChangeService declarationChanges,
            StateVariablesDefinitionType declarationType) {
        this.stateVariableDeclarationRepository = stateVariableDeclarationRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.declarationChanges = declarationChanges;
        this.declarationType = declarationType;
    }

    /**
     * Proposes {@code state/variables.yaml} for {@code desired} through the git change path (commit,
     * pull request, or nothing for a gitless project); the pull request url, or null when the row
     * change may be applied now.
     */
    private String proposeDeclarations(UUID environmentId, List<StateVariableDeclarationEntity> desired, String summary,
                                       String actor) {
        if (declarationChanges == null || declarationType == null) {
            return null;
        }
        return DeclarationChangeService.pendingPrUrl(
                declarationChanges.propose(environmentId, declarationType.toParsed(desired), summary, actor));
    }

    public List<StateVariableSummary> listByEnvironment(UUID environmentId) {
        return stateVariableDeclarationRepository.findByEnvironmentId(environmentId).stream()
                .map(StateVariableService::toSummary)
                .toList();
    }

    public Optional<StateVariableSummary> get(UUID environmentId, UUID id) {
        return stateVariableDeclarationRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(StateVariableService::toSummary);
    }

    public StateVariableSummary create(
            UUID environmentId, String key, String type, String description, JsonNode defaultValue,
            String actorPrincipal) {
        validateType(type);
        stateVariableDeclarationRepository.findByEnvironmentIdAndKey(environmentId, key).ifPresent(existing -> {
            throw new IllegalArgumentException("A state variable with key \"" + key + "\" already exists in this environment");
        });
        Instant now = Instant.now();
        StateVariableDeclarationEntity entity = StateVariableDeclarationEntity.builder()
                .environmentId(environmentId)
                .key(key)
                .type(type)
                .description(description)
                .defaultValue(defaultValue)
                .createdAt(now)
                .updatedAt(now)
                .build();
        List<StateVariableDeclarationEntity> desired = new ArrayList<>(stateVariableDeclarationRepository.findByEnvironmentId(environmentId));
        desired.add(entity);
        String pending = proposeDeclarations(environmentId, desired, "Declare state variable " + key, actorPrincipal);
        if (pending != null) {
            return toSummary(entity).withPendingPrUrl(pending);
        }
        StateVariableSummary created = toSummary(stateVariableDeclarationRepository.save(entity));
        UUID[] orgAndProject = resolveOrgAndProject(environmentId);
        auditService.record(ActorType.USER, actorPrincipal, "CREATE", "StateVariableDeclaration", created.id(),
                null, objectMapper.valueToTree(created), null, null, orgAndProject[0], orgAndProject[1], environmentId);
        return created;
    }

    public Optional<StateVariableSummary> update(
            UUID environmentId, UUID id, String key, String type, String description, JsonNode defaultValue,
            String actorPrincipal) {
        validateType(type);
        return stateVariableDeclarationRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(entity -> {
                    stateVariableDeclarationRepository.findByEnvironmentIdAndKey(environmentId, key)
                            .filter(other -> !other.getId().equals(id))
                            .ifPresent(other -> {
                                throw new IllegalArgumentException(
                                        "A state variable with key \"" + key + "\" already exists in this environment");
                            });
                    StateVariableSummary before = toSummary(entity);
                    List<StateVariableDeclarationEntity> desired = new ArrayList<>();
                    for (StateVariableDeclarationEntity row : stateVariableDeclarationRepository.findByEnvironmentId(environmentId)) {
                        desired.add(row.getId().equals(id)
                                ? StateVariableDeclarationEntity.builder().id(id).environmentId(environmentId).key(key).type(type)
                                        .description(description).defaultValue(defaultValue).build()
                                : row);
                    }
                    String pending = proposeDeclarations(environmentId, desired, "Update state variable " + key, actorPrincipal);
                    if (pending != null) {
                        return before.withPendingPrUrl(pending);
                    }
                    entity.setKey(key);
                    entity.setType(type);
                    entity.setDescription(description);
                    entity.setDefaultValue(defaultValue);
                    entity.setUpdatedAt(Instant.now());
                    StateVariableSummary after = toSummary(stateVariableDeclarationRepository.save(entity));
                    UUID[] orgAndProject = resolveOrgAndProject(environmentId);
                    auditService.record(ActorType.USER, actorPrincipal, "UPDATE", "StateVariableDeclaration", id,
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
        Optional<StateVariableDeclarationEntity> found = stateVariableDeclarationRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId));
        if (found.isEmpty()) {
            return null;
        }
        List<StateVariableDeclarationEntity> desired = stateVariableDeclarationRepository.findByEnvironmentId(environmentId).stream()
                .filter(row -> !row.getId().equals(id)).toList();
        String pending = proposeDeclarations(environmentId, desired, "Remove state variable " + found.get().getKey(), actorPrincipal);
        if (pending != null) {
            return pending;
        }
        found.ifPresent(entity -> {
                    StateVariableSummary before = toSummary(entity);
                    stateVariableDeclarationRepository.deleteById(id);
                    UUID[] orgAndProject = resolveOrgAndProject(environmentId);
                    auditService.record(ActorType.USER, actorPrincipal, "DELETE", "StateVariableDeclaration", id,
                            objectMapper.valueToTree(before), null, null, null,
                            orgAndProject[0], orgAndProject[1], environmentId);
                });
        return null;
    }

    private static void validateType(String type) {
        if (type == null || !VALID_TYPES.contains(type)) {
            throw new IllegalArgumentException("type must be one of " + VALID_TYPES + ", got: " + type);
        }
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

    private static StateVariableSummary toSummary(StateVariableDeclarationEntity entity) {
        return new StateVariableSummary(
                entity.getId(),
                entity.getEnvironmentId(),
                entity.getKey(),
                entity.getType(),
                entity.getDescription(),
                entity.getDefaultValue(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(), null);
    }
}
