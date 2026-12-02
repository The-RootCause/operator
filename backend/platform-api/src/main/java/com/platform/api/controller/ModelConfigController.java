package com.platform.api.controller;

import com.platform.api.web.NotFound;
import com.platform.api.security.OrgAccess;
import org.springframework.security.access.prepost.PreAuthorize;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.modelconfig.ModelCapabilityService;
import com.platform.application.modelconfig.ModelCapabilityService.ModelCapabilities;
import com.platform.application.modelconfig.ModelConfigQueryService;
import com.platform.application.modelconfig.ModelConnectionTestService;
import com.platform.application.modelconfig.ModelConnectionTestService.ModelTestResult;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * CRUD over project-scoped {@link ModelConfig}s (usable by every environment within that project),
 * plus two provider-facing endpoints that aren't project-scoped: {@code POST .../test-connection}
 * (verify a provider/model/key actually works, saved or not) and {@code GET /api/v1/providers} (a
 * static catalog for a data-driven provider/model picker — no DB lookup).
 *
 * <p>{@code GET .../model-configs} deliberately returns only project-scoped configs, not
 * platform-wide defaults ({@code projectId == null}) merged in — "what configs does this project
 * own" is the simplest, least-surprising read for a management UI; surfacing platform defaults as
 * selectable-but-not-owned-here is a separate UX concern for whatever screen lets an agent pick a
 * model (that screen can additionally call {@code ModelConfigQueryService.listPlatformDefaults()}
 * once such an endpoint/screen exists).
 */
@RestController
public class ModelConfigController {

    private final ModelConfigQueryService modelConfigQueryService;
    private final ModelConnectionTestService modelConnectionTestService;
    private final ModelCapabilityService modelCapabilityService;
    private final ObjectMapper objectMapper;
    private final OrgAccess orgAccess;

    public ModelConfigController(
            ModelConfigQueryService modelConfigQueryService,
            ModelConnectionTestService modelConnectionTestService,
            ModelCapabilityService modelCapabilityService,
            ObjectMapper objectMapper,
            OrgAccess orgAccess) {
        this.orgAccess = orgAccess;
        this.modelConfigQueryService = modelConfigQueryService;
        this.modelConnectionTestService = modelConnectionTestService;
        this.modelCapabilityService = modelCapabilityService;
        this.objectMapper = objectMapper;
    }

    /**
     * {@code ?purpose=chat} narrows the list to models an agent can chat with (drops embedding-only
     * models, see {@code ModelConfigQueryService.isChatCapable}) — what the agent model pickers use.
     * Omitted = every config in the project (Models page, KB embedding picker, fallback pickers).
     */
    @GetMapping("/api/v1/projects/{projectId}/model-configs")
    public List<ModelConfig> list(@PathVariable UUID projectId,
                                  @RequestParam(required = false) String purpose) {
        if (purpose == null || purpose.isBlank()) {
            return modelConfigQueryService.listByProject(projectId);
        }
        if ("chat".equalsIgnoreCase(purpose.trim())) {
            return modelConfigQueryService.listChatCapableByProject(projectId);
        }
        throw new IllegalArgumentException("purpose must be 'chat' or omitted");
    }

    @GetMapping("/api/v1/projects/{projectId}/model-configs/{id}")
    public ResponseEntity<ModelConfig> get(@PathVariable UUID projectId, @PathVariable UUID id) {
        return modelConfigQueryService.get(id)
                .filter(modelConfig -> projectId.equals(modelConfig.projectId()))
                .map(ResponseEntity::ok)
                .orElseThrow(() -> NotFound.of("Model config", id));
    }

    /**
     * {@code fallbackModelConfigId}/{@code maxRetries}/{@code retryInitialDelayMs}/
     * {@code retryBackoffMultiplier} back the fallback-model-chains feature — see
     * {@link ModelConfig}'s javadoc for the full design and {@link ModelConfigQueryService}'s
     * javadoc for the save-time validation (existence/same-project/cycle) applied to
     * {@code fallbackModelConfigId}. The three retry-tuning fields are nullable on the wire so an
     * older/simple client can omit them entirely and get this class's documented defaults.
     */
    /**
     * {@code slug}: the config's portable name used by git-tracked definitions; optional — omitted
     * derives one from {@code modelName} on create and keeps the current one on update.
     */
    public record ModelConfigRequest(
            Provider provider, String modelName, Map<String, Object> params, UUID apiKeyId,
            UUID fallbackModelConfigId, Integer maxRetries, Long retryInitialDelayMs, Double retryBackoffMultiplier,
            String slug) {

        int maxRetriesOrDefault() {
            return maxRetries != null ? maxRetries : ModelConfig.DEFAULT_MAX_RETRIES;
        }

        long retryInitialDelayMsOrDefault() {
            return retryInitialDelayMs != null ? retryInitialDelayMs : ModelConfig.DEFAULT_RETRY_INITIAL_DELAY_MS;
        }

        double retryBackoffMultiplierOrDefault() {
            return retryBackoffMultiplier != null ? retryBackoffMultiplier : ModelConfig.DEFAULT_RETRY_BACKOFF_MULTIPLIER;
        }
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/model-configs")
    public ResponseEntity<ModelConfig> create(
            @PathVariable UUID projectId, @RequestBody ModelConfigRequest request, Authentication authentication) {
        ModelConfig created = modelConfigQueryService.create(
                projectId, request.provider(), request.modelName(), toJsonNode(request.params()), request.apiKeyId(),
                request.fallbackModelConfigId(), request.maxRetriesOrDefault(), request.retryInitialDelayMsOrDefault(),
                request.retryBackoffMultiplierOrDefault(), request.slug(), AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PutMapping("/api/v1/projects/{projectId}/model-configs/{id}")
    public ResponseEntity<ModelConfig> update(
            @PathVariable UUID projectId, @PathVariable UUID id, @RequestBody ModelConfigRequest request,
            Authentication authentication) {
        return modelConfigQueryService.update(
                        id, projectId, request.provider(), request.modelName(), toJsonNode(request.params()), request.apiKeyId(),
                        request.fallbackModelConfigId(), request.maxRetriesOrDefault(), request.retryInitialDelayMsOrDefault(),
                        request.retryBackoffMultiplierOrDefault(), request.slug(), AuthenticatedPrincipals.principalId(authentication))
                .map(ResponseEntity::ok)
                .orElseThrow(() -> NotFound.of("Model config", id));
    }

    /**
     * Same ownership check as {@link #get} — {@code projectId} in the path is otherwise unused by
     * {@link ModelConfigQueryService#delete}, which deletes by raw {@code id} alone, so without
     * this filter a caller could delete a model config belonging to a different project by pairing
     * any {@code projectId} with the right {@code id}. 404s (not a 400/403) on mismatch, mirroring
     * {@code get()}'s exact convention rather than inventing a new one.
     */
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @DeleteMapping("/api/v1/projects/{projectId}/model-configs/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID projectId, @PathVariable UUID id, Authentication authentication) {
        return modelConfigQueryService.get(id)
                .filter(modelConfig -> projectId.equals(modelConfig.projectId()))
                .map(modelConfig -> {
                    modelConfigQueryService.delete(id, AuthenticatedPrincipals.principalId(authentication));
                    return ResponseEntity.noContent().<Void>build();
                })
                .orElseThrow(() -> NotFound.of("Model config", id));
    }

    public record TestConnectionRequest(
            Provider provider, String modelName, Map<String, Object> params, UUID apiKeyId, String plaintextApiKey) {
    }

    /**
     * Not environment-scoped — a config must be testable before it's ever attached to an
     * environment. The client sends exactly one of {@code apiKeyId} (an already-saved, encrypted
     * key to decrypt) / {@code plaintextApiKey} (a raw key typed into a form, not yet saved); both
     * or neither is a 400. The HTTP status is otherwise always 200 — whether the provider call
     * itself succeeded is carried in the response body, not the status code.
     */
    @PostMapping("/api/v1/model-configs/test-connection")
    public ResponseEntity<?> testConnection(@RequestBody TestConnectionRequest request) {
        boolean hasApiKeyId = request.apiKeyId() != null;
        boolean hasPlaintextKey = request.plaintextApiKey() != null && !request.plaintextApiKey().isBlank();
        if (hasApiKeyId == hasPlaintextKey) {
            return ResponseEntity.badRequest().body(Map.of(
                    "message", "Exactly one of apiKeyId or plaintextApiKey must be set"));
        }
        if (hasApiKeyId) {
            // Body-scoped: never decrypt another org's saved provider key.
            orgAccess.requireMemberOfApiKeyOrg(request.apiKeyId());
        }
        ModelTestResult result = modelConnectionTestService.test(
                request.provider(), request.modelName(), toJsonNode(request.params()),
                request.plaintextApiKey(), request.apiKeyId());
        return ResponseEntity.ok(result);
    }

    public record ProviderCatalogEntry(
            String id,
            String label,
            boolean requiresApiKey,
            boolean supportsCustomBaseUrl,
            List<String> exampleModelNames,
            boolean comingSoon) {
    }

    /** Static catalog — no DB lookup — driving a data-driven provider/model picker in the frontend. */
    @GetMapping("/api/v1/providers")
    public List<ProviderCatalogEntry> listProviders() {
        return List.of(
                new ProviderCatalogEntry("OPENAI", "OpenAI", true, false,
                        List.of("gpt-4o", "gpt-4o-mini", "gpt-4.1"), false),
                new ProviderCatalogEntry("ANTHROPIC", "Anthropic", true, false,
                        List.of("claude-sonnet-4-5", "claude-opus-4-5"), false),
                new ProviderCatalogEntry("OLLAMA", "Ollama", false, true,
                        List.of("llama3.3", "qwen2.5"), false),
                new ProviderCatalogEntry("OPENAI_COMPATIBLE", "OpenAI-Compatible", false, true,
                        List.of(), false),
                new ProviderCatalogEntry("AZURE_OPENAI", "Azure OpenAI", true, true,
                        List.of(), false),
                new ProviderCatalogEntry("BEDROCK", "Amazon Bedrock", true, false,
                        List.of("anthropic.claude-3-5-sonnet-20241022-v2:0", "amazon.titan-text-premier-v1:0"),
                        false));
    }

    /**
     * Additive, read-only, non-environment-scoped sibling to {@link #listProviders()} — answers
     * "which {@code ModelConfig.params()} knobs does this specific provider/model actually accept"
     * so the frontend's model-config edit modal can hide/disable a param the real provider API
     * would reject (e.g. OpenAI's {@code o1}/{@code o3}/{@code o4}/{@code gpt-5} reasoning models
     * rejecting {@code temperature}). Deliberately does not touch {@link #listProviders()} or
     * {@link ProviderCatalogEntry} — see {@link ModelCapabilityService}'s javadoc for the
     * (intentionally non-exhaustive) rule table. {@code modelName} is optional; a missing/blank
     * value just falls back to the provider's own defaults rather than a 400.
     */
    @GetMapping("/api/v1/model-capabilities")
    public ModelCapabilities getModelCapabilities(
            @RequestParam Provider provider, @RequestParam(required = false) String modelName) {
        return modelCapabilityService.resolve(provider, modelName);
    }

    private JsonNode toJsonNode(Map<String, Object> params) {
        return params == null ? null : objectMapper.valueToTree(params);
    }
}
