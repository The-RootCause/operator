package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.integration.ConflictException;
import com.platform.application.modelconfig.ModelCapabilityService.ModelKind;
import com.platform.application.modelconfig.ModelConfigRefs;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionPayload;
import com.platform.application.modelconnection.ModelConnectionDtos.EnvironmentSelection;
import com.platform.application.modelconnection.ModelConnectionDtos.Limits;
import com.platform.application.modelconnection.ModelConnectionDtos.ModelSelection;
import com.platform.application.modelconnection.ModelConnectionDtos.PromptCache;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.langchain4j.cache.PromptCacheConfig;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEnvironmentId;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionEnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.platform.application.modelconnection.ModelConnectionService.ROLE_DEFAULT_CHAT;
import static com.platform.application.modelconnection.ModelConnectionService.ROLE_DEFAULT_EMBEDDING;
import static com.platform.application.modelconnection.ModelConnectionSupport.blankToNull;
import static com.platform.application.modelconnection.ModelConnectionSupport.enabledModels;
import static com.platform.application.modelconnection.ModelConnectionSupport.isLegacy;
import static com.platform.application.modelconnection.ModelConnectionSupport.stripSlash;

/**
 * Writes a validated payload onto the store: connection fields, the pasted secret, per-environment
 * rows and the connection's {@code model_configs} rows, materializing the connection settings onto
 * each row (see {@link ModelConnectionService}'s class doc for the mapping). Also builds the
 * unsaved draft {@link ModelConfig} the draft test uses, the same way. Runs inside the caller's
 * transaction.
 */
@Component
public class ModelConnectionMaterializer {

    private final ModelConnectionRepository connectionRepository;
    private final ModelConnectionEnvironmentRepository connectionEnvironmentRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final CredentialRefResolver credentialRefResolver;
    private final ModelConnectionValidator validator;
    private final ModelConnectionRoles roles;
    /** Slugs for newly enabled models (unique per project). Absent → new rows get no slug. */
    private final ObjectProvider<ModelConfigRefs> modelConfigRefs;
    private final ObjectMapper objectMapper;

    public ModelConnectionMaterializer(ModelConnectionRepository connectionRepository,
                                       ModelConnectionEnvironmentRepository connectionEnvironmentRepository,
                                       ModelConfigRepository modelConfigRepository,
                                       CredentialRefResolver credentialRefResolver, ModelConnectionValidator validator,
                                       ModelConnectionRoles roles, ObjectProvider<ModelConfigRefs> modelConfigRefs,
                                       ObjectMapper objectMapper) {
        this.connectionRepository = connectionRepository;
        this.connectionEnvironmentRepository = connectionEnvironmentRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.credentialRefResolver = credentialRefResolver;
        this.validator = validator;
        this.roles = roles;
        this.modelConfigRefs = modelConfigRefs;
        this.objectMapper = objectMapper;
    }

    void applyConnectionFields(ModelConnectionEntity c, String provider, ConnectionPayload payload) {
        String ref = blankToNull(payload.credentialRef());
        if (ref != null) {
            c.setCredentialRef(ref.trim());
            c.setLegacyApiKeyId(null); // edited onto an environment secret: legacy key path ends here
        } else if (!isLegacy(c)) {
            c.setCredentialRef(null);
        }
        LanguageModelProviders.Spec spec = LanguageModelProviders.require(provider);
        c.setBaseUrl(spec.usesBaseUrl()
                ? stripSlash(Optional.ofNullable(blankToNull(payload.baseUrl())).orElse(spec.presetBaseUrl())) : null);
        c.setApiVersion(spec.usesApiVersion() ? blankToNull(payload.apiVersion()) : null);
        c.setRegion(spec.usesRegion() ? Optional.ofNullable(blankToNull(payload.region())).orElse(spec.defaultRegion()) : null);
        c.setCloudProject(spec.usesCloudProject() ? blankToNull(payload.cloudProject()) : null);
        Limits limits = payload.limits();
        c.setMaxOutputTokens(limits == null ? null : limits.maxOutputTokens());
        c.setTimeoutSeconds(limits == null ? null : limits.timeoutSeconds());
        c.setRetries(limits == null ? null : limits.retries());
        c.setPromptCache(promptCacheJson(limits == null ? null : limits.promptCache()));
        c.setFallbackModelConfigId(payload.fallback() == null ? null : payload.fallback().modelConfigId());
    }

    void storePastedSecret(UUID projectId, ConnectionPayload payload, String actor) {
        if (payload.secretValue() == null || payload.secretValue().isBlank()) {
            return;
        }
        List<UUID> targets = new ArrayList<>();
        List<EnvironmentEntity> envs = credentialRefResolver.environments(projectId);
        Map<UUID, Boolean> selected = environmentSelection(payload.environments());
        for (EnvironmentEntity env : envs) {
            if (selected.isEmpty() || Boolean.TRUE.equals(selected.get(env.getId()))) {
                targets.add(env.getId());
            }
        }
        credentialRefResolver.storeSecret(projectId, payload.credentialRef().trim(), payload.secretValue(), targets, actor);
    }

    /**
     * One row per project environment. A non-empty selection is authoritative: listed and enabled
     * means on, anything else off. An empty or missing selection keeps existing rows and enables
     * new environments.
     */
    void syncEnvironments(ModelConnectionEntity c, List<EnvironmentSelection> selection) {
        Map<UUID, Boolean> selected = environmentSelection(selection);
        for (UUID envId : selected.keySet()) {
            credentialRefResolver.environments(c.getProjectId()).stream()
                    .filter(e -> e.getId().equals(envId)).findAny()
                    .orElseThrow(() -> new IllegalArgumentException("Environment not in this project: " + envId));
        }
        for (EnvironmentEntity env : credentialRefResolver.environments(c.getProjectId())) {
            ModelConnectionEnvironmentId key = new ModelConnectionEnvironmentId(c.getId(), env.getId());
            ModelConnectionEnvironmentEntity row = connectionEnvironmentRepository.findById(key)
                    .orElseGet(() -> ModelConnectionEnvironmentEntity.builder().id(key).enabled(true).build());
            if (!selected.isEmpty()) {
                row.setEnabled(Boolean.TRUE.equals(selected.get(env.getId())));
            }
            connectionEnvironmentRepository.save(row);
        }
    }

    private static Map<UUID, Boolean> environmentSelection(List<EnvironmentSelection> selection) {
        Map<UUID, Boolean> out = new LinkedHashMap<>();
        if (selection != null) {
            for (EnvironmentSelection s : selection) {
                if (s != null && s.environmentId() != null) {
                    out.put(s.environmentId(), s.enabled() == null || s.enabled());
                }
            }
        }
        return out;
    }

    /** Creates/updates one model_configs row per enabled model; deletes rows for models turned off (409 if in use). */
    void syncModels(ModelConnectionEntity c, ConnectionPayload payload, Provider configProvider) {
        List<ModelConfigEntity> existing = modelConfigRepository.findByModelConnectionId(c.getId());
        Map<String, ModelConfigEntity> byName = new HashMap<>();
        existing.forEach(mc -> byName.put(mc.getModelName(), mc));
        List<ModelSelection> enabled = enabledModels(payload);
        Set<String> enabledIds = new HashSet<>();
        enabled.forEach(m -> enabledIds.add(m.id()));

        List<ModelConfigEntity> removed = existing.stream().filter(mc -> !enabledIds.contains(mc.getModelName())).toList();
        if (!removed.isEmpty()) {
            Set<UUID> removedIds = new HashSet<>();
            removed.forEach(mc -> removedIds.add(mc.getId()));
            List<Map<String, Object>> usages = usagesOutside(removedIds, c.getId());
            UUID fallbackId = payload.fallback() == null ? null : payload.fallback().modelConfigId();
            if (fallbackId != null && removedIds.contains(fallbackId)) {
                throw new IllegalArgumentException("The fallback model can't be one you're turning off");
            }
            if (!usages.isEmpty()) {
                throw new ConflictException("IN_USE", "Can't turn off a model that's still in use: " + describe(usages), usages);
            }
        }

        UUID fallbackId = payload.fallback() == null ? null : payload.fallback().modelConfigId();
        Limits limits = payload.limits();
        int maxRetries = limits == null || limits.retries() == null ? ModelConfig.DEFAULT_MAX_RETRIES : limits.retries() + 1;
        ModelConfigRefs refs = modelConfigRefs.getIfAvailable();
        List<ModelConfigEntity> saved = new ArrayList<>();
        for (ModelSelection m : enabled) {
            ModelConfigEntity mc = byName.get(m.id());
            if (mc == null) {
                mc = ModelConfigEntity.builder()
                        .projectId(c.getProjectId())
                        .slug(refs == null ? null : uniqueNewSlug(refs, c.getProjectId(), m.id(), saved))
                        .provider(configProvider)
                        .modelName(m.id())
                        .retryInitialDelayMs(ModelConfig.DEFAULT_RETRY_INITIAL_DELAY_MS)
                        .retryBackoffMultiplier(ModelConfig.DEFAULT_RETRY_BACKOFF_MULTIPLIER)
                        .modelConnectionId(c.getId())
                        .build();
            }
            ModelKind kind = validator.kindOf(configProvider, m);
            mc.setKind(kind.name());
            mc.setRole(blankToNull(m.role()));
            mc.setParams(materializeParams(mc.getParams(), c, kind));
            mc.setMaxRetries(maxRetries);
            if (c.getCredentialRef() != null) {
                mc.setApiKeyId(null);
            } else if (isLegacy(c)) {
                mc.setApiKeyId(c.getLegacyApiKeyId());
            }
            saved.add(mc);
        }
        saved = modelConfigRepository.saveAll(saved);
        // Fallback after ids exist; never on embedding models, never a model onto itself.
        for (ModelConfigEntity mc : saved) {
            boolean chat = !"EMBEDDING".equals(mc.getKind());
            mc.setFallbackModelConfigId(chat && fallbackId != null && !fallbackId.equals(mc.getId()) ? fallbackId : null);
        }
        modelConfigRepository.saveAll(saved);
        modelConfigRepository.deleteAll(removed);
        roles.clearRoleElsewhere(c.getProjectId(), saved, ROLE_DEFAULT_CHAT);
        roles.clearRoleElsewhere(c.getProjectId(), saved, ROLE_DEFAULT_EMBEDDING);
        // A role the payload didn't ask for is only filled in when the project has no default for it
        // at all (first connection, or the previous default was turned off): saving a connection
        // never silently takes the project default away from another connection.
        Set<UUID> removedIds = new HashSet<>();
        removed.forEach(mc -> removedIds.add(mc.getId()));
        roles.fillRoleIfVacant(c.getProjectId(), saved, removedIds, ROLE_DEFAULT_CHAT);
        roles.fillRoleIfVacant(c.getProjectId(), saved, removedIds, ROLE_DEFAULT_EMBEDDING);
    }

    /** A free slug for a new config, also unique against the not-yet-saved configs of the same batch. */
    private static String uniqueNewSlug(ModelConfigRefs refs, UUID projectId, String modelName, List<ModelConfigEntity> batch) {
        String base = refs.uniqueSlug(projectId, modelName, null);
        String candidate = base;
        for (int n = 2; batchHasSlug(batch, candidate); n++) {
            candidate = refs.uniqueSlug(projectId, base + "-" + n, null);
        }
        return candidate;
    }

    private static boolean batchHasSlug(List<ModelConfigEntity> batch, String slug) {
        return batch.stream().anyMatch(mc -> slug.equals(mc.getSlug()));
    }

    /** Connection settings → a model row's params, keeping unrelated keys (temperature, ...). */
    ObjectNode materializeParams(JsonNode existing, ModelConnectionEntity c, ModelKind kind) {
        ObjectNode params = existing instanceof ObjectNode o ? o.deepCopy() : objectMapper.createObjectNode();
        putOrRemove(params, "maxTokens", kind == ModelKind.EMBEDDING ? null : c.getMaxOutputTokens());
        putOrRemove(params, "timeoutSeconds", c.getTimeoutSeconds());
        // A migration-wrapped Ollama connection with no stored URL keeps the row's own (or the default).
        if (c.getBaseUrl() != null || !"OLLAMA".equals(c.getProvider())) {
            putOrRemove(params, "baseUrl", c.getBaseUrl());
        }
        putOrRemove(params, "apiVersion", c.getApiVersion());
        putOrRemove(params, "region", c.getRegion());
        putOrRemove(params, "project", c.getCloudProject());
        // Only written while caching is on, so a model without it keeps byte-identical params/requests.
        JsonNode cache = kind == ModelKind.EMBEDDING ? null : c.getPromptCache();
        if (cache != null && cache.path("enabled").asBoolean(false)) {
            params.set(PromptCacheConfig.PARAM_KEY, cache.deepCopy());
        } else {
            params.remove(PromptCacheConfig.PARAM_KEY);
        }
        return params;
    }

    /** {@code limits.promptCache} → the stored column: null when off, else {@code {enabled: true, ttl}}. */
    ObjectNode promptCacheJson(PromptCache promptCache) {
        if (promptCache == null || !promptCache.isEnabled()) {
            return null;
        }
        PromptCacheConfig.Ttl ttl = PromptCacheConfig.Ttl.fromWire(promptCache.ttl());
        ObjectNode node = objectMapper.createObjectNode();
        node.put("enabled", true);
        node.put("ttl", (ttl == null ? PromptCacheConfig.Ttl.FIVE_MINUTES : ttl).wire());
        return node;
    }

    private static void putOrRemove(ObjectNode node, String key, Object value) {
        if (value == null) {
            node.remove(key);
        } else if (value instanceof Integer i) {
            node.put(key, i);
        } else {
            node.put(key, value.toString());
        }
    }

    /**
     * An unsaved {@link ModelConfig} for one model of a draft payload, built exactly like
     * {@link #syncModels} would persist it, for the draft test.
     */
    ModelConfig draftModelConfig(UUID projectId, String provider, ConnectionPayload payload, ModelSelection model,
                                 Provider configProvider, UUID fallbackId) {
        ModelConnectionEntity shape = ModelConnectionEntity.builder().projectId(projectId).provider(provider).build();
        applyConnectionFields(shape, provider, payload);
        ModelKind kind = validator.kindOf(configProvider, model);
        Limits limits = payload.limits();
        int maxRetries = limits == null || limits.retries() == null ? ModelConfig.DEFAULT_MAX_RETRIES : limits.retries() + 1;
        return new ModelConfig(null, projectId, configProvider, model.id(), materializeParams(null, shape, kind), null,
                fallbackId, maxRetries, ModelConfig.DEFAULT_RETRY_INITIAL_DELAY_MS, ModelConfig.DEFAULT_RETRY_BACKOFF_MULTIPLIER);
    }

    /** Agents / KBs / other connections pointing at any of {@code ids}, ignoring {@code ownConnectionId}'s own fallback. */
    List<Map<String, Object>> usagesOutside(Set<UUID> ids, UUID ownConnectionId) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] row : connectionRepository.findUsagesOfModelConfigs(ids)) {
            String kind = String.valueOf(row[0]);
            String id = String.valueOf(row[1]);
            if ("MODEL_CONNECTION".equals(kind) && id.equals(String.valueOf(ownConnectionId))) {
                continue;
            }
            Map<String, Object> usage = new LinkedHashMap<>();
            usage.put("type", kind);
            usage.put("id", id);
            usage.put("name", row[2]);
            usage.put("modelConfigId", row[3]);
            out.add(usage);
        }
        // Fallback references from model_configs outside this connection are cleared by FK SET NULL;
        // the connection-level reference above is the one users see, so it's what blocks.
        return out;
    }

    static String describe(List<Map<String, Object>> usages) {
        return usages.stream().limit(5)
                .map(u -> String.valueOf(u.get("type")).toLowerCase(Locale.ROOT).replace('_', ' ') + " " + u.get("name"))
                .reduce((a, b) -> a + ", " + b).orElse("") + (usages.size() > 5 ? ", …" : "");
    }
}
