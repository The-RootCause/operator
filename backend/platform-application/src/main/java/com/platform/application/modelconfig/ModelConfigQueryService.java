package com.platform.application.modelconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.mapper.ModelConfigMapper;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * CRUD over {@code model_configs}, mapping {@link ModelConfigEntity} &harr; the {@code platform-domain}
 * {@link ModelConfig} record via {@link ModelConfigMapper} — same pass-through pattern as
 * {@code AgentQueryService}, but for a plain directly-editable entity (model configs aren't
 * git-synced like agents/tools, so there's no {@code GitChangeProposalService} flow here).
 *
 * <p><b>Fallback model chains — save-time validation</b> (see {@link ModelConfig}'s javadoc for the
 * full feature design): {@code create}/{@code update} both call {@link #validateFallbackChain},
 * which — whenever a non-null {@code fallbackModelConfigId} is supplied — rejects (with
 * {@link IllegalArgumentException}, mapped to a 400 by {@code GlobalExceptionHandler} per this
 * codebase's convention) a fallback target that: doesn't exist, isn't in the same project (or
 * isn't another platform-wide default when {@code projectId} is null on both), or would create
 * a cycle anywhere in the resulting chain (not just a direct self-reference — an
 * {@code A -> B -> C -> A} chain is caught too, by walking the whole chain). This is the save-time
 * half of the mandatory cycle-detection requirement; {@code platform-langchain4j}'s
 * {@code ModelFallbackChainResolver} re-checks at runtime as defense in depth.
 */
@Service
public class ModelConfigQueryService {

    private static final int MAX_ALLOWED_RETRIES = 20;
    private static final long MAX_ALLOWED_RETRY_INITIAL_DELAY_MS = 60_000L;

    private final ModelConfigRepository modelConfigRepository;
    private final ModelConfigMapper modelConfigMapper;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    /** Slugs (unique per project). Optional; absent → derived without a uniqueness check. */
    private final ObjectProvider<ModelConfigRefs> modelConfigRefs;

    private String slugFor(UUID projectId, String requested, String modelName, UUID selfId) {
        ModelConfigRefs refs = modelConfigRefs.getIfAvailable();
        if (requested != null && !requested.isBlank()) {
            return refs == null ? requested.trim() : refs.requireAvailable(projectId, requested, selfId);
        }
        return refs == null ? ModelConfigRefs.slugify(modelName) : refs.uniqueSlug(projectId, modelName, selfId);
    }

    public ModelConfigQueryService(
            ModelConfigRepository modelConfigRepository, ModelConfigMapper modelConfigMapper,
            ProjectRepository projectRepository,
            AuditService auditService, ObjectMapper objectMapper,
            ObjectProvider<ModelConfigRefs> modelConfigRefs) {
        this.modelConfigRefs = modelConfigRefs;
        this.modelConfigRepository = modelConfigRepository;
        this.modelConfigMapper = modelConfigMapper;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /**
     * {@code audit_log.organization_id} is NOT NULL; every project-scoped mutation must resolve it.
     * Returns {@code null} if the project can't be resolved (e.g. {@code projectId} is null — a
     * platform-wide default — or was deleted out from under a stale reference).
     */
    private UUID resolveOrg(UUID projectId) {
        if (projectId == null) {
            return null;
        }
        return projectRepository.findById(projectId).map(ProjectEntity::getOrganizationId).orElse(null);
    }

    public List<ModelConfig> listByProject(UUID projectId) {
        return modelConfigRepository.findByProjectId(projectId).stream().map(modelConfigMapper::toDomain).toList();
    }

    /**
     * The project's model configs an agent can actually chat with — everything except embedding-only
     * models (the agent model pickers used to offer {@code text-embedding-3-small} /
     * {@code nomic-embed-text}, which break chat). See {@link #isChatCapable}.
     */
    public List<ModelConfig> listChatCapableByProject(UUID projectId) {
        return modelConfigRepository.findByProjectId(projectId).stream()
                .filter(ModelConfigQueryService::isChatCapable)
                .map(modelConfigMapper::toDomain)
                .toList();
    }

    private static final ModelCapabilityService CAPABILITIES = new ModelCapabilityService();

    /**
     * Chat-capable = any {@code model_configs.kind} other than {@code EMBEDDING} ({@code CHAT_TOOLS},
     * {@code CHAT}, {@code REASONING}). A row with no {@code kind} (a config created outside the
     * language-model-connection wizard) falls back to the same capability registry the wizard uses
     * ({@link ModelCapabilityService#describe}: registry match, else "id contains embed").
     */
    public static boolean isChatCapable(ModelConfigEntity entity) {
        String kind = entity.getKind();
        if (kind != null && !kind.isBlank()) {
            return !ModelCapabilityService.ModelKind.EMBEDDING.name().equalsIgnoreCase(kind.trim());
        }
        return CAPABILITIES.describe(entity.getProvider(), entity.getModelName()).kind()
                != ModelCapabilityService.ModelKind.EMBEDDING;
    }

    /** Platform-wide default model configs, i.e. {@code projectId == null}. */
    public List<ModelConfig> listPlatformDefaults() {
        return modelConfigRepository.findByProjectIdIsNull().stream().map(modelConfigMapper::toDomain).toList();
    }

    public Optional<ModelConfig> get(UUID id) {
        return modelConfigRepository.findById(id).map(modelConfigMapper::toDomain);
    }

    public ModelConfig create(
            UUID projectId, Provider provider, String modelName, JsonNode params, UUID apiKeyId,
            UUID fallbackModelConfigId, int maxRetries, long retryInitialDelayMs, double retryBackoffMultiplier,
            String actorPrincipal) {
        return create(projectId, provider, modelName, params, apiKeyId, fallbackModelConfigId, maxRetries,
                retryInitialDelayMs, retryBackoffMultiplier, null, actorPrincipal);
    }

    /** {@code slug}: null/blank derives a free one from {@code modelName}; otherwise validated and must be free. */
    public ModelConfig create(
            UUID projectId, Provider provider, String modelName, JsonNode params, UUID apiKeyId,
            UUID fallbackModelConfigId, int maxRetries, long retryInitialDelayMs, double retryBackoffMultiplier,
            String slug, String actorPrincipal) {
        validateRetryConfig(maxRetries, retryInitialDelayMs, retryBackoffMultiplier);
        // id is null (not yet assigned) on create — a brand-new row can't already be a member of any
        // existing cycle, but validateFallbackChain still confirms the target exists/same-project.
        validateFallbackChain(null, projectId, fallbackModelConfigId);
        ModelConfigEntity entity = ModelConfigEntity.builder()
                .projectId(projectId)
                .slug(slugFor(projectId, slug, modelName, null))
                .provider(provider)
                .modelName(modelName)
                .params(params)
                .apiKeyId(apiKeyId)
                .fallbackModelConfigId(fallbackModelConfigId)
                .maxRetries(maxRetries)
                .retryInitialDelayMs(retryInitialDelayMs)
                .retryBackoffMultiplier(retryBackoffMultiplier)
                .build();
        ModelConfig created = modelConfigMapper.toDomain(modelConfigRepository.save(entity));
        UUID orgId = resolveOrg(projectId);
        auditService.record(ActorType.USER, actorPrincipal, "CREATE", "ModelConfig", created.id(),
                null, objectMapper.valueToTree(created), null, null, orgId, projectId, null);
        return created;
    }

    public Optional<ModelConfig> update(
            UUID id, UUID projectId, Provider provider, String modelName, JsonNode params, UUID apiKeyId,
            UUID fallbackModelConfigId, int maxRetries, long retryInitialDelayMs, double retryBackoffMultiplier,
            String actorPrincipal) {
        return update(id, projectId, provider, modelName, params, apiKeyId, fallbackModelConfigId, maxRetries,
                retryInitialDelayMs, retryBackoffMultiplier, null, actorPrincipal);
    }

    /**
     * {@code slug}: null/blank keeps the current one. Renaming a slug does not rewrite git-tracked
     * files that reference the old one (they then fail to resolve) — the UI warns about that.
     */
    public Optional<ModelConfig> update(
            UUID id, UUID projectId, Provider provider, String modelName, JsonNode params, UUID apiKeyId,
            UUID fallbackModelConfigId, int maxRetries, long retryInitialDelayMs, double retryBackoffMultiplier,
            String slug, String actorPrincipal) {
        validateRetryConfig(maxRetries, retryInitialDelayMs, retryBackoffMultiplier);
        validateFallbackChain(id, projectId, fallbackModelConfigId);
        return modelConfigRepository.findById(id).map(entity -> {
            ModelConfig before = modelConfigMapper.toDomain(entity);
            entity.setProjectId(projectId);
            if (slug != null && !slug.isBlank() && !slug.trim().equals(entity.getSlug())) {
                entity.setSlug(slugFor(projectId, slug, modelName, id));
            } else if (entity.getSlug() == null || entity.getSlug().isBlank()) {
                entity.setSlug(slugFor(projectId, null, modelName, id));
            }
            entity.setProvider(provider);
            entity.setModelName(modelName);
            entity.setParams(params);
            entity.setApiKeyId(apiKeyId);
            entity.setFallbackModelConfigId(fallbackModelConfigId);
            entity.setMaxRetries(maxRetries);
            entity.setRetryInitialDelayMs(retryInitialDelayMs);
            entity.setRetryBackoffMultiplier(retryBackoffMultiplier);
            ModelConfig after = modelConfigMapper.toDomain(modelConfigRepository.save(entity));
            UUID orgId = resolveOrg(projectId);
            auditService.record(ActorType.USER, actorPrincipal, "UPDATE", "ModelConfig", id,
                    objectMapper.valueToTree(before), objectMapper.valueToTree(after), null, null,
                    orgId, projectId, null);
            return after;
        });
    }

    private void validateRetryConfig(int maxRetries, long retryInitialDelayMs, double retryBackoffMultiplier) {
        if (maxRetries < 1 || maxRetries > MAX_ALLOWED_RETRIES) {
            throw new IllegalArgumentException(
                    "maxRetries must be between 1 and " + MAX_ALLOWED_RETRIES + " (got " + maxRetries + ")");
        }
        if (retryInitialDelayMs < 0 || retryInitialDelayMs > MAX_ALLOWED_RETRY_INITIAL_DELAY_MS) {
            throw new IllegalArgumentException(
                    "retryInitialDelayMs must be between 0 and " + MAX_ALLOWED_RETRY_INITIAL_DELAY_MS
                            + " (got " + retryInitialDelayMs + ")");
        }
        if (retryBackoffMultiplier < 1.0) {
            throw new IllegalArgumentException(
                    "retryBackoffMultiplier must be >= 1.0 (got " + retryBackoffMultiplier + ")");
        }
    }

    /**
     * Rejects a {@code fallbackModelConfigId} that doesn't exist, isn't in the same project, or
     * would create a cycle. {@code idBeingSaved} is {@code null} on create (the row has no id yet —
     * see {@link #create}) and the real id on update.
     */
    private void validateFallbackChain(UUID idBeingSaved, UUID projectId, UUID fallbackModelConfigId) {
        if (fallbackModelConfigId == null) {
            return;
        }
        if (fallbackModelConfigId.equals(idBeingSaved)) {
            throw new IllegalArgumentException("A model config cannot be its own fallback (fallbackModelConfigId "
                    + "must not equal the model config's own id)");
        }
        ModelConfigEntity fallbackEntity = modelConfigRepository.findById(fallbackModelConfigId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "fallbackModelConfigId does not reference an existing model config: " + fallbackModelConfigId));
        if (!Objects.equals(fallbackEntity.getProjectId(), projectId)) {
            throw new IllegalArgumentException(
                    "fallbackModelConfigId must reference a model config in the same project "
                            + "(or another platform-wide default when projectId is null)");
        }
        // Walk the chain starting at the proposed fallback, following each hop's own
        // fallbackModelConfigId, watching for it ever looping back to idBeingSaved (a direct cycle,
        // e.g. A -> B -> A) or to any node already visited in this walk (a cycle not involving
        // idBeingSaved at all, e.g. saving A -> B where B -> C -> B already existed).
        Set<UUID> visited = new HashSet<>();
        if (idBeingSaved != null) {
            visited.add(idBeingSaved);
        }
        UUID currentId = fallbackModelConfigId;
        while (currentId != null) {
            if (!visited.add(currentId)) {
                throw new IllegalArgumentException(
                        "fallbackModelConfigId would create a cycle in the fallback model chain (revisits "
                                + currentId + ")");
            }
            currentId = modelConfigRepository.findById(currentId)
                    .map(ModelConfigEntity::getFallbackModelConfigId)
                    .orElse(null);
        }
    }

    /** Idempotent: a delete of an already-absent id is a no-op, not an error. */
    public void delete(UUID id, String actorPrincipal) {
        modelConfigRepository.findById(id).ifPresent(entity -> {
            ModelConfig before = modelConfigMapper.toDomain(entity);
            modelConfigRepository.deleteById(id);
            UUID orgId = resolveOrg(before.projectId());
            auditService.record(ActorType.USER, actorPrincipal, "DELETE", "ModelConfig", id,
                    objectMapper.valueToTree(before), null, null, null,
                    orgId, before.projectId(), null);
        });
    }
}
