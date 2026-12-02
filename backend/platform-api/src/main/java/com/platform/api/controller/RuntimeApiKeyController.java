package com.platform.api.controller;

import com.platform.api.web.NotFound;
import org.springframework.security.access.prepost.PreAuthorize;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.apikey.RuntimeApiKeyManagementService;
import com.platform.application.apikey.RuntimeApiKeyManagementService.IssuedRuntimeApiKey;
import com.platform.application.apikey.RuntimeApiKeySummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Management endpoints for runtime API keys — the customer-facing credentials that authenticate
 * inbound calls to the Voiceflow-compatible {@code POST /state/user/{userId}/interact} endpoint
 * ({@link VoiceflowCompatConversationController}). These sit behind the normal session/JWT chains
 * ({@code /api/v1/**}), unlike the runtime keys they issue, which authenticate a completely
 * separate {@code /state/user/**} chain — see {@code SecurityConfig}'s class javadoc.
 *
 * <p>Every response here is a {@link RuntimeApiKeySummary}, which never carries {@code keyHash}.
 * The one exception is {@link #create}, whose response also carries the plaintext secret — shown
 * exactly once, the same "never shown again after creation" pattern {@code ApiKeyController} uses
 * for provider keys. Do not add a response type or log statement to this controller that exposes
 * either the hash or the plaintext outside of that single creation response.
 *
 * <p>Managed in the UI on the project's Integrations page ({@code features/platform/runtime-api-keys}).
 */
@RestController
@PreAuthorize("@orgAccess.atLeast('ADMIN')")
@RequestMapping("/api/v1/projects/{projectId}/runtime-api-keys")
@Tag(name = "Runtime API Keys", description = "Customer-facing keys authenticating the Voiceflow-compatible interact endpoint")
public class RuntimeApiKeyController {

    private final RuntimeApiKeyManagementService runtimeApiKeyManagementService;

    public RuntimeApiKeyController(RuntimeApiKeyManagementService runtimeApiKeyManagementService) {
        this.runtimeApiKeyManagementService = runtimeApiKeyManagementService;
    }

    @Operation(summary = "List runtime API keys for a project",
            description = "Never includes key hashes or plaintext values — only id/name/keyPrefix/timestamps "
                    + "(createdAt, revokedAt, lastUsedAt: last successful authentication, accurate to the minute; null = never used).")
    @GetMapping
    public List<RuntimeApiKeySummary> list(@Parameter(description = "Project id") @PathVariable UUID projectId) {
        return runtimeApiKeyManagementService.listByProject(projectId);
    }

    public record CreateRuntimeApiKeyRequest(String name) {
    }

    public record CreateRuntimeApiKeyResponse(RuntimeApiKeySummary summary, String plaintextValue) {
    }

    @Operation(summary = "Issue a new runtime API key",
            description = "Generates a new 'rtk_live_<32 url-safe chars>' secret, stores only its prefix + a "
                    + "one-way SHA-256 hash, and returns the plaintext secret exactly once in this response. "
                    + "It cannot be recovered afterwards — store it securely on the caller's side immediately.")
    @PostMapping
    public ResponseEntity<CreateRuntimeApiKeyResponse> create(
            @Parameter(description = "Project id this key will be scoped to") @PathVariable UUID projectId,
            @RequestBody CreateRuntimeApiKeyRequest request,
            Authentication authentication) {
        IssuedRuntimeApiKey issued = runtimeApiKeyManagementService.create(
                projectId, request.name(), AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new CreateRuntimeApiKeyResponse(issued.summary(), issued.plaintextValue()));
    }

    @Operation(summary = "Revoke a runtime API key",
            description = "Sets revokedAt; the key immediately stops authenticating the interact endpoint. "
                    + "Irreversible — issue a new key if access is needed again.")
    @DeleteMapping("/{keyId}")
    public ResponseEntity<Void> revoke(
            @PathVariable UUID projectId, @PathVariable UUID keyId, Authentication authentication) {
        return runtimeApiKeyManagementService.revoke(projectId, keyId, AuthenticatedPrincipals.principalId(authentication))
                .map(summary -> ResponseEntity.noContent().<Void>build())
                .orElseThrow(() -> NotFound.of("API key", keyId));
    }
}
