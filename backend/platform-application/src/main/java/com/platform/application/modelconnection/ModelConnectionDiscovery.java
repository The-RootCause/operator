package com.platform.application.modelconnection;

import com.platform.application.apikey.ApiKeyService;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.ConnectionsCatalog;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.modelconfig.ModelCapabilityService;
import com.platform.application.modelconfig.ModelCapabilityService.ModelInfo;
import com.platform.application.modelconfig.ModelCapabilityService.ModelKind;
import com.platform.application.modelconnection.ModelConnectionDtos.CredentialsRequest;
import com.platform.application.modelconnection.ModelConnectionDtos.DiscoverResult;
import com.platform.application.modelconnection.ModelConnectionDtos.DiscoveredModel;
import com.platform.application.modelconnection.ModelConnectionDtos.VerifyResult;
import com.platform.application.outbound.OutboundUrlPolicy;
import com.platform.domain.Provider;
import com.platform.langchain4j.discovery.ModelDiscoveryClient;
import com.platform.langchain4j.discovery.ModelDiscoveryClient.DiscoveryRequest;
import com.platform.langchain4j.discovery.ModelDiscoveryClient.DiscoveryResult;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.platform.application.modelconnection.ModelConnectionSupport.DEFAULT_OLLAMA_BASE_URL;
import static com.platform.application.modelconnection.ModelConnectionSupport.blankToNull;
import static com.platform.application.modelconnection.ModelConnectionSupport.configProviderOf;
import static com.platform.application.modelconnection.ModelConnectionSupport.requiresKey;

/**
 * Talking to a provider before (or without) saving: resolving the key a draft call uses, the
 * wizard's verify and discover calls, mapping listed models onto wizard rows, and the UI copy for
 * failed provider calls. Shared by {@link ModelConnectionService} and {@link ModelConnectionDraftTester}.
 */
@Component
public class ModelConnectionDiscovery {

    private final ModelConnectionRepository connectionRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final ApiKeyService apiKeyService;
    private final CredentialRefResolver credentialRefResolver;
    private final ConnectionsCatalog catalog;
    private final ModelCapabilityService capabilities;
    private final ModelDiscoveryClient discoveryClient;
    private final ModelConnectionValidator validator;

    public ModelConnectionDiscovery(ModelConnectionRepository connectionRepository, ModelConfigRepository modelConfigRepository,
                                    ApiKeyService apiKeyService, CredentialRefResolver credentialRefResolver,
                                    ConnectionsCatalog catalog, ModelCapabilityService capabilities,
                                    ModelDiscoveryClient discoveryClient, ModelConnectionValidator validator) {
        this.connectionRepository = connectionRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.apiKeyService = apiKeyService;
        this.credentialRefResolver = credentialRefResolver;
        this.catalog = catalog;
        this.capabilities = capabilities;
        this.discoveryClient = discoveryClient;
        this.validator = validator;
    }

    /** A key resolved for a verify/discover/test call, never returned to the client (only {@code keyHint}). */
    record ResolvedCredential(String value, String keyHint, String problem, UUID environmentId, String environmentName) {

        boolean usable() {
            return problem == null;
        }
    }

    /**
     * Resolves the key a draft call should use. Order: pasted {@code secretValue}, then
     * {@code credentialRef} in {@code environmentId} (default: the project's default environment),
     * then a saved connection's legacy key. A provider that needs no key (OpenAI-compatible
     * without auth, e.g. Ollama) resolves to an empty value.
     */
    ResolvedCredential resolveCredential(UUID projectId, String credentialRef, String secretValue, UUID environmentId,
                                         UUID connectionId) {
        CredentialRefResolver.validate(blankToNull(credentialRef));
        EnvironmentEntity env = environmentFor(projectId, environmentId);
        UUID envId = env == null ? null : env.getId();
        String envName = env == null ? null : env.getName();
        if (secretValue != null && !secretValue.isBlank()) {
            return new ResolvedCredential(secretValue, CredentialRefResolver.keyHint(secretValue), null, envId, envName);
        }
        if (credentialRef != null && !credentialRef.isBlank()) {
            if (envId == null) {
                return new ResolvedCredential(null, null, "no environment", null, null);
            }
            CredentialRefResolver.Resolution r = credentialRefResolver.resolve(credentialRef, envId);
            return r.ok() ? new ResolvedCredential(r.value(), r.keyHint(), null, envId, envName)
                    : new ResolvedCredential(null, null, r.problem(), envId, envName);
        }
        if (connectionId != null) {
            ModelConnectionEntity connection = connectionRepository.findById(connectionId)
                    .orElseThrow(() -> new NoSuchElementException("Model connection not found: " + connectionId));
            if (!connection.getProjectId().equals(projectId)) {
                throw new NoSuchElementException("Model connection not found: " + connectionId);
            }
            if (connection.getCredentialRef() != null) {
                return resolveCredential(projectId, connection.getCredentialRef(), null, environmentId, null);
            }
            if (connection.getLegacyApiKeyId() != null) {
                String value = apiKeyService.decrypt(connection.getLegacyApiKeyId());
                return new ResolvedCredential(value, CredentialRefResolver.keyHint(value), null, envId, envName);
            }
        }
        return new ResolvedCredential("", null, null, envId, envName);
    }

    VerifyResult verify(UUID projectId, CredentialsRequest request) {
        String provider = validator.normalizeProvider(request.provider());
        ResolvedCredential credential = resolveCredential(projectId, request.credentialRef(), request.secretValue(),
                request.environmentId(), request.connectionId());
        if (!credential.usable()) {
            return new VerifyResult(false, null, missingKeyMessage(request.credentialRef(), credential), null, null, null);
        }
        if (requiresKey(provider) && (credential.value() == null || credential.value().isBlank())) {
            return new VerifyResult(false, null, "Enter a key or pick a secret", null, null, null);
        }
        DiscoveryResult result = discoveryClient.listModels(discoveryRequest(projectId, provider, request.baseUrl(),
                request.apiVersion(), request.region(), request.cloudProject(), credential.value(), request.connectionId()));
        int count = result.models().isEmpty() ? capabilities.curatedModels(domainProviderFor(provider, request.connectionId())).size()
                : (int) result.models().stream().filter(m -> capabilities.isLanguageModel(m.id())).count();
        return new VerifyResult(result.ok(), result.ok() ? credential.keyHint() : null,
                result.ok() ? (credential.value() == null || credential.value().isBlank() ? "Endpoint reachable" : "Key verified")
                        : friendlyFailure(provider, result), result.httpStatus(), result.latencyMs(),
                result.ok() ? count : null);
    }

    DiscoverResult discover(UUID projectId, CredentialsRequest request) {
        String provider = validator.normalizeProvider(request.provider());
        ResolvedCredential credential = resolveCredential(projectId, request.credentialRef(), request.secretValue(),
                request.environmentId(), request.connectionId());
        if (!credential.usable()) {
            throw new IllegalArgumentException(missingKeyMessage(request.credentialRef(), credential));
        }
        if (requiresKey(provider) && (credential.value() == null || credential.value().isBlank())) {
            throw new IllegalArgumentException("Enter a key or pick a secret");
        }
        DiscoveryResult result = discoveryClient.listModels(discoveryRequest(projectId, provider, request.baseUrl(),
                request.apiVersion(), request.region(), request.cloudProject(), credential.value(), request.connectionId()));
        if (!result.ok()) {
            throw new IllegalArgumentException(friendlyFailure(provider, result));
        }
        Provider domainProvider = domainProviderFor(provider, request.connectionId());
        List<ModelDiscoveryClient.DiscoveredModel> raw = result.models();
        boolean curated = raw.isEmpty() && !capabilities.curatedModels(domainProvider).isEmpty();
        if (curated) {
            // No list-models API (Vertex AI): the registry's curated list for the provider.
            raw = capabilities.curatedModels(domainProvider).stream()
                    .map(id -> new ModelDiscoveryClient.DiscoveredModel(id, null, null)).toList();
        }
        List<DiscoveredModel> models = mapDiscovered(domainProvider, raw);
        String message = curated ? "Curated list: this provider has no list-models API, so any model id you type also works"
                : models.isEmpty() && "AZURE_OPENAI".equals(provider)
                ? "This resource doesn't list deployments: type your deployment names" : null;
        return new DiscoverResult(models.size(), models, message);
    }

    /**
     * Provider ids → wizard rows: drops non-text models (images, audio, moderation), enriches kind,
     * context and dimensions from the capabilities registry (unknown → {@code CHAT}), de-duplicates,
     * and sorts known models first, then by id.
     */
    List<DiscoveredModel> mapDiscovered(Provider provider, List<ModelDiscoveryClient.DiscoveredModel> raw) {
        Map<String, DiscoveredModel> byId = new LinkedHashMap<>();
        List<ModelInfo> infos = new ArrayList<>();
        for (ModelDiscoveryClient.DiscoveredModel m : raw) {
            if (m.id() == null || m.id().isBlank() || !capabilities.isLanguageModel(m.id()) || byId.containsKey(m.id())) {
                continue;
            }
            // Azure: the deployment name is the id; the underlying model drives enrichment.
            ModelInfo info = capabilities.describe(provider, m.underlyingModel() != null ? m.underlyingModel() : m.id());
            ModelKind kind = "EMBEDDING".equals(m.providerKind()) ? ModelKind.EMBEDDING : info.kind();
            byId.put(m.id(), new DiscoveredModel(m.id(), kind.name(), info.contextTokens(),
                    kind == ModelKind.EMBEDDING ? info.dimensions() : null, null));
            infos.add(new ModelInfo(m.id(), kind, info.contextTokens(), info.dimensions(), null, null, info.known()));
        }
        Map<String, Boolean> known = new HashMap<>();
        infos.forEach(i -> known.put(i.modelId(), i.known()));
        Set<String> suggested = capabilities.suggest(new ArrayList<>(byId.keySet()));
        return byId.values().stream()
                .map(d -> suggested.contains(d.id())
                        ? new DiscoveredModel(d.id(), d.kind(), d.contextTokens(), d.dimensions(), true) : d)
                .sorted(Comparator.comparing((DiscoveredModel d) -> !known.getOrDefault(d.id(), false))
                        .thenComparing(DiscoveredModel::id))
                .toList();
    }

    DiscoveryRequest discoveryRequest(UUID projectId, String provider, String baseUrl, String apiVersion, String region,
                                      String cloudProject, String key, UUID connectionId) {
        Provider domainProvider = domainProviderFor(provider, connectionId);
        LanguageModelProviders.Spec spec = LanguageModelProviders.require(provider);
        String effectiveBase = blankToNull(baseUrl);
        if (effectiveBase == null) {
            effectiveBase = domainProvider == Provider.OLLAMA ? DEFAULT_OLLAMA_BASE_URL : spec.presetBaseUrl();
        }
        OutboundUrlPolicy.rejectCloudMetadataTarget(effectiveBase, "Base URL");
        String effectiveRegion = blankToNull(region) != null ? blankToNull(region) : spec.defaultRegion();
        return new DiscoveryRequest(domainProvider, key, effectiveBase, blankToNull(apiVersion), effectiveRegion,
                blankToNull(cloudProject), LanguageModelProviders.discoveryPreset(provider));
    }

    /**
     * UI copy for a failed provider call. Examples: "OpenAI rejected this key (401). Check that it's
     * active and has access to the models API." and "Couldn't reach host.docker.internal:28999. Is
     * the server running?".
     */
    String friendlyFailure(String provider, DiscoveryResult result) {
        String name = catalog.find(ConnectionType.LANGUAGE_MODEL, provider).map(ConnectionsCatalog.Entry::name).orElse(provider);
        if ("OPENAI_COMPATIBLE".equals(provider)) {
            name = "The endpoint";
        }
        return friendlyFailure(name, result.httpStatus(), result.message());
    }

    static String friendlyFailure(String name, Integer status, String raw) {
        if (status != null) {
            return switch (status) {
                case 401 -> name + " rejected this key (401). Check that it's active and has access to the models API.";
                case 403 -> name + " accepted the key but refused access (403). Check the key's permissions or project.";
                case 404 -> name + " answered 404. Check the base URL (OpenAI-style endpoints usually end in /v1).";
                case 429 -> name + " is rate-limiting this key (429). Try again in a moment.";
                default -> status >= 500 ? name + " had a server error (" + status + "). Try again shortly."
                        : name + " answered HTTP " + status + ". " + (raw == null ? "" : raw);
            };
        }
        if (raw != null && raw.startsWith("Could not reach ")) {
            return "Couldn't reach " + raw.substring("Could not reach ".length()) + ". Is the server running?";
        }
        if (raw != null && raw.startsWith("Timed out")) {
            return name + " didn't answer in time. Check the URL and that the server is up.";
        }
        return raw;
    }

    Provider domainProviderFor(String provider, UUID connectionId) {
        if (connectionId != null) {
            Optional<ModelConnectionEntity> c = connectionRepository.findById(connectionId);
            if (c.isPresent() && provider.equals(c.get().getProvider())) {
                return configProviderOf(c.get(), modelConfigRepository.findByModelConnectionId(connectionId));
            }
        }
        return LanguageModelProviders.require(provider).configProvider();
    }

    private EnvironmentEntity environmentFor(UUID projectId, UUID environmentId) {
        List<EnvironmentEntity> envs = credentialRefResolver.environments(projectId);
        if (environmentId != null) {
            return envs.stream().filter(e -> e.getId().equals(environmentId)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Environment not in this project: " + environmentId));
        }
        return envs.isEmpty() ? null : envs.get(0);
    }

    static String missingKeyMessage(String credentialRef, ResolvedCredential credential) {
        String where = credential.environmentName() == null ? "" : " in " + credential.environmentName();
        return (credentialRef == null ? "Key" : credentialRef) + " can't be used" + where + ": " + credential.problem();
    }
}
