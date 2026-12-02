package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.connections.CredentialStatus;
import com.platform.application.modelconfig.ModelCapabilityService;
import com.platform.application.modelconfig.ModelCapabilityService.ModelInfo;
import com.platform.application.modelconfig.ModelCapabilityService.ModelKind;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionModelView;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionView;
import com.platform.application.modelconnection.ModelConnectionDtos.EnvironmentView;
import com.platform.application.modelconnection.ModelConnectionDtos.Fallback;
import com.platform.application.modelconnection.ModelConnectionDtos.LastTestView;
import com.platform.application.modelconnection.ModelConnectionDtos.Limits;
import com.platform.application.modelconnection.ModelConnectionDtos.PromptCache;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ApiKeyEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEnvironmentEntity;
import com.platform.persistence.jpa.repository.ApiKeyRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionEnvironmentRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.platform.application.modelconnection.ModelConnectionSupport.DEFAULT_OLLAMA_BASE_URL;
import static com.platform.application.modelconnection.ModelConnectionSupport.blankToNull;
import static com.platform.application.modelconnection.ModelConnectionSupport.configProviderOf;
import static com.platform.application.modelconnection.ModelConnectionSupport.isLegacy;

/** Entity → {@link ConnectionView} read model: models, limits, per-environment availability, last test. */
@Component
public class ModelConnectionViews {

    private final ModelConnectionEnvironmentRepository connectionEnvironmentRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final CredentialRefResolver credentialRefResolver;
    private final ModelCapabilityService capabilities;

    public ModelConnectionViews(ModelConnectionEnvironmentRepository connectionEnvironmentRepository,
                                ModelConfigRepository modelConfigRepository, ApiKeyRepository apiKeyRepository,
                                CredentialRefResolver credentialRefResolver, ModelCapabilityService capabilities) {
        this.connectionEnvironmentRepository = connectionEnvironmentRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.credentialRefResolver = credentialRefResolver;
        this.capabilities = capabilities;
    }

    ConnectionView toView(ModelConnectionEntity c) {
        List<ModelConfigEntity> configs = modelConfigRepository.findByModelConnectionId(c.getId());
        Provider domainProvider = configProviderOf(c, configs);
        List<ConnectionModelView> models = configs.stream()
                .sorted(Comparator.comparing(ModelConfigEntity::getModelName))
                .map(mc -> {
                    ModelInfo info = capabilities.describe(mc.getProvider(), mc.getModelName());
                    String kind = effectiveKind(mc.getKind(), info);
                    return new ConnectionModelView(mc.getId(), mc.getModelName(), kind, true, mc.getRole(),
                            info.contextTokens(), "EMBEDDING".equals(kind) ? info.dimensions() : null);
                })
                .toList();
        String baseUrl = c.getBaseUrl();
        if (baseUrl == null && domainProvider == Provider.OLLAMA) {
            baseUrl = DEFAULT_OLLAMA_BASE_URL;
        }
        return new ConnectionView(c.getId(), c.getProjectId(), c.getProvider(), c.getName(), c.getCredentialRef(),
                isLegacy(c) ? "LEGACY_API_KEY" : blankToNull(c.getCredentialRef()) == null ? "NONE" : "SECRET_REF", baseUrl, c.getApiVersion(), c.getRegion(),
                c.getCloudProject(), models,
                new Limits(c.getMaxOutputTokens(), c.getTimeoutSeconds(), c.getRetries(), promptCacheView(c.getPromptCache())),
                c.getFallbackModelConfigId() == null ? null : new Fallback(c.getFallbackModelConfigId()),
                environmentViews(c), lastTestOf(c.getLastTest()), c.getCreatedAt(), c.getUpdatedAt());
    }

    /**
     * Stored kind wins, except the V4 migration's coarse {@code CHAT} guess, which the registry
     * refines when it knows better (gpt-4o-mini → CHAT_TOOLS).
     */
    static String effectiveKind(String stored, ModelInfo info) {
        if (stored == null) {
            return info.kind().name();
        }
        if ("CHAT".equals(stored) && info.known() && info.kind() != ModelKind.CHAT && info.kind() != ModelKind.EMBEDDING) {
            return info.kind().name();
        }
        return stored;
    }

    /** Per-environment availability: the enabled flag plus credential resolution in that environment. */
    List<EnvironmentView> environmentViews(ModelConnectionEntity c) {
        Map<UUID, ModelConnectionEnvironmentEntity> rows = new HashMap<>();
        connectionEnvironmentRepository.findById_ModelConnectionId(c.getId()).forEach(r -> rows.put(r.getId().getEnvironmentId(), r));
        List<EnvironmentView> out = new ArrayList<>();
        for (EnvironmentEntity env : credentialRefResolver.environments(c.getProjectId())) {
            ModelConnectionEnvironmentEntity row = rows.get(env.getId());
            boolean enabled = row == null || row.isEnabled();
            CredentialStatus status;
            String problem;
            String hint = null;
            if (isLegacy(c)) {
                Optional<ApiKeyEntity> key = apiKeyRepository.findById(c.getLegacyApiKeyId());
                boolean live = key.isPresent() && key.get().getRevokedAt() == null;
                status = live ? CredentialStatus.OK : CredentialStatus.INVALID;
                problem = live ? null : "key revoked";
            } else {
                CredentialRefResolver.Resolution r = credentialRefResolver.resolve(c.getCredentialRef(), env.getId());
                status = r.status();
                problem = r.problem();
                hint = r.keyHint();
            }
            JsonNode envTest = row == null ? null : row.getLastTest();
            if (problem == null && envTest != null && "FAILED".equals(envTest.path("status").asText(null))) {
                problem = "test failed";
            }
            out.add(new EnvironmentView(env.getId(), env.getName(), enabled, status.name(), enabled ? problem : null, hint));
        }
        return out;
    }

    static LastTestView lastTestOf(JsonNode node) {
        if (node == null || node.isNull() || !node.hasNonNull("status")) {
            return null;
        }
        Instant at = null;
        try {
            at = node.hasNonNull("at") ? Instant.parse(node.get("at").asText()) : null;
        } catch (Exception ignored) {
            // malformed timestamp: show the status without a time
        }
        return new LastTestView(node.get("status").asText(), at,
                node.hasNonNull("failedEnvironment") ? node.get("failedEnvironment").asText() : null);
    }

    /** The stored column → the read model; null (field omitted) when caching was never turned on. */
    static PromptCache promptCacheView(JsonNode stored) {
        if (stored == null || !stored.isObject() || !stored.path("enabled").asBoolean(false)) {
            return null;
        }
        return new PromptCache(true, stored.path("ttl").asText("5m"));
    }
}
