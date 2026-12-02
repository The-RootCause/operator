package com.platform.api.controller;

import com.platform.api.web.NotFound;
import org.springframework.security.access.prepost.PreAuthorize;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.apikey.ApiKeyService;
import com.platform.application.apikey.ApiKeyManagementService;
import com.platform.application.apikey.ApiKeySummary;
import com.platform.domain.Provider;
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
 * API-key management for an organization. {@code POST} accepts a plaintext secret in the request
 * body (over TLS, never logged) and delegates encryption/storage to {@link ApiKeyService}; every
 * response here is an {@link ApiKeySummary}, which deliberately never carries
 * {@code encryptedValue} or any decrypted plaintext. Do not add a response type or log statement
 * to this controller that exposes either.
 */
@RestController
@PreAuthorize("@orgAccess.atLeast('ADMIN')")
@RequestMapping("/api/v1/orgs/{orgId}/api-keys")
public class ApiKeyController {

    private final ApiKeyManagementService apiKeyManagementService;

    public ApiKeyController(ApiKeyManagementService apiKeyManagementService) {
        this.apiKeyManagementService = apiKeyManagementService;
    }

    @GetMapping
    public List<ApiKeySummary> list(@PathVariable UUID orgId) {
        return apiKeyManagementService.listByOrganization(orgId);
    }

    public record CreateApiKeyRequest(String scope, Provider provider, String name, String plaintextValue) {
    }

    @PostMapping
    public ResponseEntity<ApiKeySummary> create(
            @PathVariable UUID orgId, @RequestBody CreateApiKeyRequest request, Authentication authentication) {
        ApiKeySummary summary = apiKeyManagementService.create(
                orgId, request.scope(), request.provider(), request.name(), request.plaintextValue(),
                AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED).body(summary);
    }

    @DeleteMapping("/{keyId}")
    public ResponseEntity<Void> revoke(
            @PathVariable UUID orgId, @PathVariable UUID keyId, Authentication authentication) {
        return apiKeyManagementService.revoke(orgId, keyId, AuthenticatedPrincipals.principalId(authentication))
                .map(summary -> ResponseEntity.noContent().<Void>build())
                .orElseThrow(() -> NotFound.of("API key", keyId));
    }
}
