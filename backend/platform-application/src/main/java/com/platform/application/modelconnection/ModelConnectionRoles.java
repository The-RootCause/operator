package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.modelconnection.ModelConnectionDtos.DeleteImpact;
import com.platform.application.modelconnection.ModelConnectionDtos.RoleSuccessor;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.platform.application.modelconnection.ModelConnectionService.ROLE_DEFAULT_CHAT;
import static com.platform.application.modelconnection.ModelConnectionService.ROLE_DEFAULT_EMBEDDING;

/**
 * The project-default roles ({@code DEFAULT_CHAT}, {@code DEFAULT_EMBEDDING}) on {@code model_configs}
 * rows: explicit picks clear the role elsewhere, vacant roles are filled on save, and deleting the
 * holder's connection hands the role to a healthy, kind-matching model. Runs inside
 * the caller's transaction ({@link ModelConnectionService}).
 */
@Component
public class ModelConnectionRoles {

    private final ModelConnectionRepository connectionRepository;
    private final ModelConfigRepository modelConfigRepository;

    public ModelConnectionRoles(ModelConnectionRepository connectionRepository, ModelConfigRepository modelConfigRepository) {
        this.connectionRepository = connectionRepository;
        this.modelConfigRepository = modelConfigRepository;
    }

    /** True when {@code mc} may hold {@code role}: chat-ish kinds for DEFAULT_CHAT, embeddings for DEFAULT_EMBEDDING. */
    static boolean eligibleFor(ModelConfigEntity mc, String role) {
        boolean embedding = "EMBEDDING".equals(mc.getKind());
        return ROLE_DEFAULT_EMBEDDING.equals(role) == embedding;
    }

    /** Gives {@code role} to the first eligible row of {@code candidates} when no row in the project holds it. */
    void fillRoleIfVacant(UUID projectId, List<ModelConfigEntity> candidates, Set<UUID> ignoredIds, String role) {
        boolean held = modelConfigRepository.findByProjectIdAndRole(projectId, role).stream()
                .anyMatch(mc -> !ignoredIds.contains(mc.getId()));
        if (held) {
            return;
        }
        candidates.stream().filter(mc -> !ignoredIds.contains(mc.getId()) && eligibleFor(mc, role)).findFirst()
                .ifPresent(mc -> {
                    mc.setRole(role);
                    modelConfigRepository.save(mc);
                });
    }

    /** An explicit pick in {@code saved} takes {@code role} away from every other row in the project. */
    void clearRoleElsewhere(UUID projectId, List<ModelConfigEntity> saved, String role) {
        Optional<ModelConfigEntity> holder = saved.stream().filter(mc -> role.equals(mc.getRole())).findFirst();
        if (holder.isEmpty()) {
            return;
        }
        for (ModelConfigEntity other : modelConfigRepository.findByProjectIdAndRole(projectId, role)) {
            if (!other.getId().equals(holder.get().getId())) {
                other.setRole(null);
                modelConfigRepository.save(other);
            }
        }
    }

    /**
     * What deleting a connection does to the project defaults: for each project-default role
     * its models hold, the model that would take it over, or empty when none qualifies. A successor
     * must
     * <ul>
     *   <li>be of a kind that can hold the role ({@link #eligibleFor}),</li>
     *   <li>belong to another connection whose last test PASSED: a default never moves onto a model
     *       known to fail (401, unreachable, no key) or never tested.</li>
     * </ul>
     * Among those: the deleted connection's provider first, then the same kind as the model that
     * held the role, then the oldest connection, then model name. Roles another remaining model
     * already holds are left out (nothing changes for them). Pure: nothing is saved.
     */
    Map<String, Optional<ModelConfigEntity>> planVacatedRoles(UUID projectId, ModelConnectionEntity deletedConnection,
                                                              List<ModelConfigEntity> deleted) {
        UUID deletedId = deletedConnection.getId();
        String deletedProvider = deletedConnection.getProvider();
        Set<UUID> deletedConfigIds = new HashSet<>();
        deleted.forEach(d -> deletedConfigIds.add(d.getId()));
        List<ModelConfigEntity> remaining = modelConfigRepository.findByProjectId(projectId).stream()
                .filter(mc -> !Objects.equals(mc.getModelConnectionId(), deletedId))
                .filter(mc -> !deletedConfigIds.contains(mc.getId()))
                .toList();
        Map<UUID, Optional<ModelConnectionEntity>> owners = new HashMap<>();
        Function<ModelConfigEntity, Optional<ModelConnectionEntity>> ownerOf = mc ->
                mc.getModelConnectionId() == null ? Optional.empty()
                        : owners.computeIfAbsent(mc.getModelConnectionId(), connectionRepository::findById);
        Map<String, Optional<ModelConfigEntity>> out = new LinkedHashMap<>();
        for (String role : List.of(ROLE_DEFAULT_CHAT, ROLE_DEFAULT_EMBEDDING)) {
            Optional<ModelConfigEntity> vacating = deleted.stream().filter(mc -> role.equals(mc.getRole())).findFirst();
            if (vacating.isEmpty() || remaining.stream().anyMatch(mc -> role.equals(mc.getRole()))) {
                continue;
            }
            String vacatingKind = vacating.get().getKind();
            Optional<ModelConfigEntity> next = remaining.stream()
                    .filter(mc -> eligibleFor(mc, role))
                    .filter(mc -> ownerOf.apply(mc).map(ModelConnectionRoles::lastTestPassed).orElse(false))
                    .min(Comparator
                            .comparing((ModelConfigEntity mc) -> !ownerOf.apply(mc)
                                    .map(o -> Objects.equals(o.getProvider(), deletedProvider)).orElse(false))
                            .thenComparing(mc -> !Objects.equals(mc.getKind(), vacatingKind))
                            .thenComparing(mc -> ownerOf.apply(mc).map(ModelConnectionEntity::getCreatedAt)
                                    .orElse(Instant.MAX), Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(mc -> mc.getModelName() == null ? "" : mc.getModelName()));
            out.put(role, next);
        }
        return out;
    }

    /** True when the connection's last recorded test passed. */
    static boolean lastTestPassed(ModelConnectionEntity c) {
        JsonNode t = c.getLastTest();
        return t != null && "PASSED".equals(t.path("status").asText(null));
    }

    /**
     * After a connection's models are deleted: applies {@link #planVacatedRoles}. Returns the plan
     * (role → new holder, or empty when the role is left unset; the project then has no default,
     * which {@link ModelRoleDefaults} reports as empty).
     */
    Map<String, Optional<ModelConfigEntity>> reassignVacatedRoles(UUID projectId, ModelConnectionEntity deletedConnection,
                                                                  List<ModelConfigEntity> deleted) {
        Map<String, Optional<ModelConfigEntity>> plan = planVacatedRoles(projectId, deletedConnection, deleted);
        plan.forEach((role, next) -> next.ifPresent(mc -> {
            mc.setRole(role);
            modelConfigRepository.save(mc);
        }));
        return plan;
    }

    /** {@link #planVacatedRoles} for {@code connection}, as the delete confirmation shows it. Saves nothing. */
    DeleteImpact deleteImpact(ModelConnectionEntity connection) {
        List<RoleSuccessor> roles = new ArrayList<>();
        planVacatedRoles(connection.getProjectId(), connection, modelConfigRepository.findByModelConnectionId(connection.getId()))
                .forEach((role, next) -> roles.add(next
                        .map(mc -> {
                            ModelConnectionEntity owner = connectionRepository.findById(mc.getModelConnectionId()).orElse(null);
                            return new RoleSuccessor(role, mc.getId(), mc.getModelName(),
                                    owner == null ? null : owner.getId(), owner == null ? null : owner.getName(),
                                    owner == null ? null : owner.getProvider());
                        })
                        .orElse(new RoleSuccessor(role, null, null, null, null, null))));
        return new DeleteImpact(roles);
    }
}
