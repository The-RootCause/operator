package com.platform.application.modelconnection;

import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.ConnectionsCatalog;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.modelconfig.ModelCapabilityService;
import com.platform.application.modelconfig.ModelCapabilityService.ModelKind;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionPayload;
import com.platform.application.modelconnection.ModelConnectionDtos.Limits;
import com.platform.application.modelconnection.ModelConnectionDtos.ModelSelection;
import com.platform.application.outbound.OutboundUrlPolicy;
import com.platform.domain.Provider;
import com.platform.langchain4j.cache.PromptCacheConfig;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static com.platform.application.modelconnection.ModelConnectionService.ROLE_DEFAULT_CHAT;
import static com.platform.application.modelconnection.ModelConnectionService.ROLE_DEFAULT_EMBEDDING;
import static com.platform.application.modelconnection.ModelConnectionSupport.blankToNull;
import static com.platform.application.modelconnection.ModelConnectionSupport.configProviderOf;
import static com.platform.application.modelconnection.ModelConnectionSupport.enabledModels;
import static com.platform.application.modelconnection.ModelConnectionSupport.isLegacy;
import static com.platform.application.modelconnection.ModelConnectionSupport.requiresKey;

/**
 * Payload rules shared by the draft test ({@link ModelConnectionDraftTester}) and the save
 * ({@link ModelConnectionService}): provider normalization, field/role/limit/fallback validation,
 * model kinds, and the test-required hash the two must agree on.
 */
@Component
public class ModelConnectionValidator {

    static final List<String> HASH_EXCLUDED_KEYS = List.of("testRunId", "name", "environments");
    /**
     * Connection providers that can turn on {@code limits.promptCache} (docs/prompt-caching.md):
     * cache breakpoints for Anthropic, OpenAI-compatible gateways (OpenRouter is one) and Bedrock
     * (Converse cache points, Claude and Nova models only; other Bedrock models ignore it), automatic
     * provider caching for OpenAI / Azure OpenAI. Other presets may reject content-block
     * {@code cache_control}, so they can't enable it.
     */
    static final Set<String> PROMPT_CACHE_PROVIDERS =
            Set.of("ANTHROPIC", "OPENAI_COMPATIBLE", "OPENROUTER", "BEDROCK", "OPENAI", "AZURE_OPENAI");

    private final ModelConfigRepository modelConfigRepository;
    private final TestRunRegistry testRunRegistry;
    private final ConnectionsCatalog catalog;
    private final ModelCapabilityService capabilities;

    public ModelConnectionValidator(ModelConfigRepository modelConfigRepository, TestRunRegistry testRunRegistry,
                                    ConnectionsCatalog catalog, ModelCapabilityService capabilities) {
        this.modelConfigRepository = modelConfigRepository;
        this.testRunRegistry = testRunRegistry;
        this.catalog = catalog;
        this.capabilities = capabilities;
    }

    /** SHA-256 the draft test and the save must agree on (excludes testRunId, name, environments). */
    String hash(ConnectionPayload payload) {
        ConnectionPayload withoutRun = new ConnectionPayload(payload.provider(), payload.name(), payload.credentialRef(),
                payload.secretValue(), payload.baseUrl(), payload.apiVersion(), payload.region(), payload.cloudProject(),
                payload.models(), payload.limits(), payload.fallback(), payload.environments(), null);
        return testRunRegistry.hash(withoutRun, HASH_EXCLUDED_KEYS);
    }

    void requireTested(UUID projectId, ConnectionPayload payload) {
        testRunRegistry.requirePassing(projectId, ConnectionType.LANGUAGE_MODEL, payload.testRunId(), hash(payload));
    }

    /** Payload rules shared by the draft test and the save (400 on violation). */
    void validatePayload(UUID projectId, String provider, ConnectionPayload payload, ModelConnectionEntity existing) {
        CredentialRefResolver.validate(blankToNull(payload.credentialRef()));
        if (payload.secretValue() != null && !payload.secretValue().isBlank()
                && (payload.credentialRef() == null || payload.credentialRef().isBlank())) {
            throw new IllegalArgumentException("Name the secret to save the pasted key as (credentialRef, e.g. secrets.OPENAI_KEY)");
        }
        boolean hasCredential = (payload.credentialRef() != null && !payload.credentialRef().isBlank())
                || (existing != null && isLegacy(existing));
        if (requiresKey(provider) && !hasCredential) {
            throw new IllegalArgumentException("credentialRef is required for " + provider);
        }
        LanguageModelProviders.Spec spec = LanguageModelProviders.require(provider);
        Provider configProvider = existing == null ? spec.configProvider()
                : configProviderOf(existing, modelConfigRepository.findByModelConnectionId(existing.getId()));
        if (spec.baseUrlRequired() && configProvider != Provider.OLLAMA && blankToNull(payload.baseUrl()) == null) {
            throw new IllegalArgumentException(("AZURE_OPENAI".equals(provider) ? "Endpoint" : "Base URL") + " is required");
        }
        if (spec.usesCloudProject() && blankToNull(payload.cloudProject()) == null) {
            throw new IllegalArgumentException(("VERTEX_AI".equals(provider) ? "GCP project id" : "Project id") + " is required");
        }
        if (payload.baseUrl() != null && !payload.baseUrl().isBlank()
                && !payload.baseUrl().trim().matches("(?i)^https?://.+")) {
            throw new IllegalArgumentException("Base URL must start with http:// or https://");
        }
        // Admin-configured, so private hosts (Ollama on the host, vLLM in Docker) stay allowed -
        // but never the cloud metadata service.
        OutboundUrlPolicy.rejectCloudMetadataTarget(payload.baseUrl(), "Base URL");
        List<ModelSelection> enabled = enabledModels(payload);
        if (enabled.isEmpty()) {
            throw new IllegalArgumentException("Turn on at least one model");
        }
        Set<String> seen = new HashSet<>();
        int chatDefaults = 0;
        int embeddingDefaults = 0;
        for (ModelSelection m : enabled) {
            if (m.id() == null || m.id().isBlank()) {
                throw new IllegalArgumentException("Every model needs an id");
            }
            if (!seen.add(m.id())) {
                throw new IllegalArgumentException("Model listed twice: " + m.id());
            }
            ModelKind kind = kindOf(configProvider, m);
            if (ROLE_DEFAULT_CHAT.equals(m.role())) {
                chatDefaults++;
                if (kind == ModelKind.EMBEDDING) {
                    throw new IllegalArgumentException(m.id() + " is an embedding model and can't be the default chat model");
                }
            } else if (ROLE_DEFAULT_EMBEDDING.equals(m.role())) {
                embeddingDefaults++;
                if (kind != ModelKind.EMBEDDING) {
                    throw new IllegalArgumentException(m.id() + " isn't an embedding model and can't be the default embedding model");
                }
            } else if (m.role() != null && !m.role().isBlank()) {
                throw new IllegalArgumentException("Unknown role " + m.role() + " (DEFAULT_CHAT | DEFAULT_EMBEDDING | null)");
            }
        }
        if (chatDefaults > 1 || embeddingDefaults > 1) {
            throw new IllegalArgumentException("Only one default chat and one default embedding model per project");
        }
        Limits limits = payload.limits();
        if (limits != null) {
            checkRange("maxOutputTokens", limits.maxOutputTokens(), 1, 1_000_000);
            checkRange("timeoutSeconds", limits.timeoutSeconds(), 1, 600);
            checkRange("retries", limits.retries(), 0, 10);
            if (limits.promptCache() != null && limits.promptCache().ttl() != null
                    && PromptCacheConfig.Ttl.fromWire(limits.promptCache().ttl()) == null) {
                throw new IllegalArgumentException("promptCache.ttl must be 5m or 1h");
            }
            if (limits.promptCache() != null && limits.promptCache().isEnabled()
                    && !PROMPT_CACHE_PROVIDERS.contains(provider)) {
                throw new IllegalArgumentException("Prompt caching isn't available for " + provider);
            }
        }
        if (payload.fallback() != null && payload.fallback().modelConfigId() != null) {
            UUID fallbackId = payload.fallback().modelConfigId();
            ModelConfigEntity target = modelConfigRepository.findById(fallbackId)
                    .orElseThrow(() -> new IllegalArgumentException("Fallback model not found: " + fallbackId));
            if (!projectId.equals(target.getProjectId())) {
                throw new IllegalArgumentException("The fallback model must belong to this project");
            }
            if ("EMBEDDING".equals(target.getKind())) {
                throw new IllegalArgumentException("The fallback must be a chat model");
            }
            if (existing != null) {
                Set<UUID> own = new HashSet<>();
                modelConfigRepository.findByModelConnectionId(existing.getId()).forEach(mc -> own.add(mc.getId()));
                if (!own.contains(fallbackId)) {
                    // Walk the target's chain: reaching one of this connection's models would be a cycle.
                    Set<UUID> visited = new HashSet<>();
                    UUID current = target.getFallbackModelConfigId();
                    while (current != null && visited.add(current)) {
                        if (own.contains(current)) {
                            throw new IllegalArgumentException("That fallback already falls back to this connection (cycle)");
                        }
                        current = modelConfigRepository.findById(current).map(ModelConfigEntity::getFallbackModelConfigId).orElse(null);
                    }
                }
            }
        }
    }

    private static void checkRange(String field, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            throw new IllegalArgumentException(field + " must be between " + min + " and " + max);
        }
    }

    ModelKind kindOf(Provider configProvider, ModelSelection m) {
        if (m.kind() != null && !m.kind().isBlank()) {
            try {
                return ModelKind.valueOf(m.kind().trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown model kind " + m.kind());
            }
        }
        return capabilities.describe(configProvider, m.id()).kind();
    }

    /** Contract provider id → catalog-validated id. {@code OLLAMA} is accepted as OpenAI-compatible. */
    String normalizeProvider(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("provider is required");
        }
        String p = raw.trim().toUpperCase(Locale.ROOT);
        catalog.requireAvailable(ConnectionType.LANGUAGE_MODEL, p);
        LanguageModelProviders.require(p);
        return p;
    }

    String nameOrDefault(String name, String provider) {
        if (name != null && !name.isBlank()) {
            return name.trim();
        }
        return catalog.find(ConnectionType.LANGUAGE_MODEL, provider).map(ConnectionsCatalog.Entry::name).orElse(provider);
    }
}
