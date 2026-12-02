package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.integration.ConflictException;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionPayload;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionView;
import com.platform.application.modelconnection.ModelConnectionDtos.CredentialsRequest;
import com.platform.application.modelconnection.ModelConnectionDtos.DeleteImpact;
import com.platform.application.modelconnection.ModelConnectionDtos.DiscoverResult;
import com.platform.application.modelconnection.ModelConnectionDtos.FieldSpec;
import com.platform.application.modelconnection.ModelConnectionDtos.VerifyResult;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEnvironmentId;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionEnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.platform.application.modelconnection.ModelConnectionSupport.configProviderOf;

/**
 * Language-model connections (docs/integrations-contract.md v2 §1): verify / discover / CRUD.
 *
 * <p><b>Model rows.</b> A connection's enabled models are ordinary {@code model_configs} rows
 * ({@code model_connection_id} set), so agents and knowledge bases keep referencing
 * {@code modelConfigId} and the existing chat assembly, fallback engine and embedding paths keep
 * working unchanged. Saving a connection <em>materializes</em> its settings onto every row:
 * <ul>
 *   <li>{@code limits.maxOutputTokens} becomes {@code params.maxTokens};</li>
 *   <li>{@code limits.timeoutSeconds} becomes {@code params.timeoutSeconds} (read by
 *       {@code ChatModelFactoryImpl});</li>
 *   <li>{@code limits.retries} becomes {@code max_retries = retries + 1} (the executor counts
 *       attempts);</li>
 *   <li>{@code fallback} becomes {@code fallback_model_config_id} on every chat model;</li>
 *   <li>the connection fields become {@code params.baseUrl}, {@code apiVersion} and
 *       {@code region}.</li>
 * </ul>
 * Other params already on a row ({@code temperature}, ...) are preserved.
 *
 * <p><b>Disabling or removing a model</b> deletes its row, but only when nothing uses it.
 * Otherwise the save is a 409 {@code IN_USE} naming the agents, KBs and connections that still
 * point at it, so an agent's {@code modelConfigId} never dangles.
 *
 * <p><b>Roles.</b> {@code DEFAULT_CHAT} and {@code DEFAULT_EMBEDDING} are unique per project.
 * Setting one explicitly (a {@code role} in the payload, i.e. the user picked it in the wizard's
 * Models step) clears it on any other row in the project. A role nobody asked for is only filled in
 * when the project has no holder for it yet; deleting the holder's connection hands the role to
 * another eligible model (oldest connection first), so the project keeps a default whenever one
 * can exist. See {@link ModelRoleDefaults} for where they're read.
 *
 * <p><b>Structure.</b> This class is the transactional facade the controller, the summary provider
 * and the draft tester use (CRUD, audit, test-required enforcement). The work is done by
 * collaborators that run inside its transactions: {@link ModelConnectionValidator} (payload rules,
 * the test hash), {@link ModelConnectionDiscovery} (credential resolution, verify/discover),
 * {@link ModelConnectionMaterializer} (connection fields, environment rows, model rows and their
 * params), {@link ModelConnectionRoles} (project-default roles) and {@link ModelConnectionViews}
 * (read model).
 */
@Service
public class ModelConnectionService {

    public static final String ROLE_DEFAULT_CHAT = "DEFAULT_CHAT";
    public static final String ROLE_DEFAULT_EMBEDDING = "DEFAULT_EMBEDDING";

    private final ModelConnectionRepository connectionRepository;
    private final ModelConnectionEnvironmentRepository connectionEnvironmentRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final ProjectRepository projectRepository;
    private final ModelConnectionValidator validator;
    private final ModelConnectionDiscovery discovery;
    private final ModelConnectionMaterializer materializer;
    private final ModelConnectionRoles roles;
    private final ModelConnectionViews views;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public ModelConnectionService(ModelConnectionRepository connectionRepository,
                                  ModelConnectionEnvironmentRepository connectionEnvironmentRepository,
                                  ModelConfigRepository modelConfigRepository, ProjectRepository projectRepository,
                                  ModelConnectionValidator validator, ModelConnectionDiscovery discovery,
                                  ModelConnectionMaterializer materializer, ModelConnectionRoles roles,
                                  ModelConnectionViews views, AuditService auditService, ObjectMapper objectMapper) {
        this.connectionRepository = connectionRepository;
        this.connectionEnvironmentRepository = connectionEnvironmentRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.projectRepository = projectRepository;
        this.validator = validator;
        this.discovery = discovery;
        this.materializer = materializer;
        this.roles = roles;
        this.views = views;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    // =============================================================================================
    // Verify / discover / wizard fields
    // =============================================================================================

    public VerifyResult verify(UUID projectId, CredentialsRequest request) {
        return discovery.verify(projectId, request);
    }

    public DiscoverResult discover(UUID projectId, CredentialsRequest request) {
        return discovery.discover(projectId, request);
    }

    /** Wizard fields per provider, mirroring the vector-database fields endpoint. */
    public List<FieldSpec> fields(String rawProvider) {
        return LanguageModelProviders.require(validator.normalizeProvider(rawProvider)).fields();
    }

    // =============================================================================================
    // Read
    // =============================================================================================

    @Transactional(readOnly = true)
    public List<ConnectionView> list(UUID projectId) {
        return connectionRepository.findByProjectIdOrderByCreatedAtAsc(projectId).stream().map(views::toView).toList();
    }

    @Transactional(readOnly = true)
    public ConnectionView get(UUID id) {
        return views.toView(requireConnection(id));
    }

    public UUID projectIdOf(UUID connectionId) {
        return requireConnection(connectionId).getProjectId();
    }

    ModelConnectionEntity requireConnection(UUID id) {
        return connectionRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Model connection not found: " + id));
    }

    List<ModelConfigEntity> modelsOf(UUID connectionId) {
        return modelConfigRepository.findByModelConnectionId(connectionId);
    }

    // =============================================================================================
    // Write
    // =============================================================================================

    /** SHA-256 the draft test and the save must agree on (excludes testRunId, name, environments). */
    public String hash(ConnectionPayload payload) {
        return validator.hash(payload);
    }

    @Transactional
    public ConnectionView create(UUID projectId, ConnectionPayload payload, String actor) {
        ProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + projectId));
        String provider = validator.normalizeProvider(payload.provider());
        validator.requireTested(projectId, payload);
        validator.validatePayload(projectId, provider, payload, null);
        Instant now = Instant.now();
        ModelConnectionEntity c = ModelConnectionEntity.builder()
                .projectId(projectId)
                .provider(provider)
                .name(validator.nameOrDefault(payload.name(), provider))
                .createdAt(now)
                .updatedAt(now)
                .build();
        materializer.applyConnectionFields(c, provider, payload);
        c.setLastTest(passedTestNode(now));
        c = connectionRepository.save(c);
        materializer.storePastedSecret(projectId, payload, actor);
        materializer.syncEnvironments(c, payload.environments());
        materializer.syncModels(c, payload, configProviderOf(c, List.of()));
        ConnectionView view = views.toView(c);
        auditService.record(ActorType.USER, actor, "CREATE", "ModelConnection", c.getId(), null,
                objectMapper.valueToTree(view), null, null, project.getOrganizationId(), projectId, null);
        return view;
    }

    @Transactional
    public ConnectionView update(UUID id, ConnectionPayload payload, String actor) {
        ModelConnectionEntity c = requireConnection(id);
        UUID projectId = c.getProjectId();
        ProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + projectId));
        String provider = validator.normalizeProvider(payload.provider());
        if (!provider.equals(c.getProvider())) {
            throw new IllegalArgumentException("A connection's provider can't change (" + c.getProvider() + " → " + provider
                    + "); create a new connection instead");
        }
        validator.requireTested(projectId, payload);
        validator.validatePayload(projectId, provider, payload, c);
        ConnectionView before = views.toView(c);
        Provider configProvider = configProviderOf(c, modelsOf(c.getId()));
        if (payload.name() != null && !payload.name().isBlank()) {
            c.setName(payload.name().trim());
        }
        materializer.applyConnectionFields(c, provider, payload);
        Instant now = Instant.now();
        c.setUpdatedAt(now);
        c.setLastTest(passedTestNode(now));
        c = connectionRepository.save(c);
        materializer.storePastedSecret(projectId, payload, actor);
        materializer.syncEnvironments(c, payload.environments());
        materializer.syncModels(c, payload, configProvider);
        ConnectionView after = views.toView(c);
        auditService.record(ActorType.USER, actor, "UPDATE", "ModelConnection", id, objectMapper.valueToTree(before),
                objectMapper.valueToTree(after), null, null, project.getOrganizationId(), projectId, null);
        return after;
    }

    @Transactional
    public void delete(UUID id, String actor) {
        ModelConnectionEntity c = requireConnection(id);
        List<ModelConfigEntity> configs = modelsOf(id);
        Set<UUID> configIds = new HashSet<>();
        configs.forEach(mc -> configIds.add(mc.getId()));
        List<Map<String, Object>> usages = materializer.usagesOutside(configIds, id);
        if (!usages.isEmpty()) {
            throw new ConflictException("IN_USE", "This connection's models are still in use: "
                    + ModelConnectionMaterializer.describe(usages), usages);
        }
        ConnectionView before = views.toView(c);
        // Child rows first: this connection's configs may be each other's fallback (FK SET NULL is fine).
        modelConfigRepository.deleteAll(configs);
        connectionEnvironmentRepository.deleteById_ModelConnectionId(id);
        connectionRepository.delete(c);
        // Deleting the project default must not leave the project without one when another healthy
        // model can take over.
        // Only onto a healthy, kind-matching model; otherwise the role is left unset.
        Map<String, Optional<ModelConfigEntity>> reassigned = roles.reassignVacatedRoles(c.getProjectId(), c, configs);
        UUID orgId = projectRepository.findById(c.getProjectId()).map(ProjectEntity::getOrganizationId).orElse(null);
        ObjectNode after = null;
        if (!reassigned.isEmpty()) {
            after = objectMapper.createObjectNode();
            ObjectNode roleNode = after.putObject("reassignedRoles");
            reassigned.forEach((role, mc) -> {
                if (mc.isPresent()) {
                    roleNode.put(role, mc.get().getId().toString());
                } else {
                    roleNode.putNull(role);
                }
            });
        }
        auditService.record(ActorType.USER, actor, "DELETE", "ModelConnection", id, objectMapper.valueToTree(before), after,
                null, null, orgId, c.getProjectId(), null);
    }

    /** What deleting connection {@code id} would do to the project defaults (shown in the delete confirmation). */
    @Transactional(readOnly = true)
    public DeleteImpact deleteImpact(UUID id) {
        return roles.deleteImpact(requireConnection(id));
    }

    private ObjectNode passedTestNode(Instant at) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("status", "PASSED");
        node.put("at", at.toString());
        node.putNull("failedEnvironment");
        return node;
    }

    /** Records a draft test's outcome on a saved connection (when the test was run while editing it). */
    @Transactional
    public void recordLastTest(UUID connectionId, boolean passed, String failedEnvironment, UUID environmentId) {
        connectionRepository.findById(connectionId).ifPresent(c -> {
            ObjectNode node = objectMapper.createObjectNode();
            node.put("status", passed ? "PASSED" : "FAILED");
            node.put("at", Instant.now().toString());
            if (failedEnvironment == null) {
                node.putNull("failedEnvironment");
            } else {
                node.put("failedEnvironment", failedEnvironment);
            }
            c.setLastTest(node);
            connectionRepository.save(c);
            if (environmentId != null) {
                ModelConnectionEnvironmentId key = new ModelConnectionEnvironmentId(connectionId, environmentId);
                connectionEnvironmentRepository.findById(key).ifPresent(row -> {
                    row.setLastTest(node);
                    connectionEnvironmentRepository.save(row);
                });
            }
        });
    }
}
