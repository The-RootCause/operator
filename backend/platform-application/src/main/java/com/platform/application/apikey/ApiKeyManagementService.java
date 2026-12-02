package com.platform.application.apikey;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ApiKeyEntity;
import com.platform.persistence.jpa.entity.ApiKeyScope;
import com.platform.persistence.jpa.repository.ApiKeyRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read/revoke pass-through over {@code api_keys}, mapping to {@link ApiKeySummary} — never
 * {@code ApiKeyEntity} directly — so {@code encryptedValue} and any decrypted plaintext can never
 * leak into a controller response. {@code platform-api} depends on {@code platform-application}
 * but never {@code platform-persistence} directly, so this service (not the controller) is also
 * where the request's {@code scope} string is parsed to the persistence-layer {@link ApiKeyScope}
 * enum before delegating the actual encrypt+store to {@link ApiKeyService#store}, which this class
 * does not duplicate.
 */
@Service
public class ApiKeyManagementService {

    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyService apiKeyService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public ApiKeyManagementService(
            ApiKeyRepository apiKeyRepository, ApiKeyService apiKeyService,
            AuditService auditService, ObjectMapper objectMapper) {
        this.apiKeyRepository = apiKeyRepository;
        this.apiKeyService = apiKeyService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public List<ApiKeySummary> listByOrganization(UUID organizationId) {
        return apiKeyRepository.findByOrganizationId(organizationId).stream()
                .map(ApiKeyManagementService::toSummary)
                .toList();
    }

    /** Looks up a single key by id, regardless of organization. Used to build the response right
     * after {@code ApiKeyService.store(...)}, which only returns the new id. */
    public Optional<ApiKeySummary> get(UUID id) {
        return apiKeyRepository.findById(id).map(ApiKeyManagementService::toSummary);
    }

    /** Parses {@code scope} (expected to be {@code "PLATFORM"} or {@code "PROVIDER"}), delegates
     * the actual encrypt+store to {@link ApiKeyService#store}, and returns the newly created key's
     * summary — never its encrypted or plaintext value. */
    public ApiKeySummary create(UUID organizationId, String scope, Provider provider, String name,
                                 String plaintextValue, String createdByPrincipal) {
        ApiKeyScope apiKeyScope = ApiKeyScope.valueOf(scope);
        UUID id = apiKeyService.store(organizationId, apiKeyScope, provider, name, plaintextValue, createdByPrincipal);
        ApiKeySummary created = get(id).orElseThrow(() -> new IllegalStateException("Newly created api key " + id + " not found"));
        // Never audits the plaintext/encrypted value itself - only the non-secret summary fields.
        auditService.record(ActorType.USER, createdByPrincipal, "CREATE", "ApiKey", id,
                null, objectMapper.valueToTree(created), null, null, organizationId, null, null);
        return created;
    }

    /** Sets {@code revokedAt = now} and saves, scoped to the given organization so one org can't
     * revoke another's key by guessing its id. Empty if no such key exists in that organization. */
    public Optional<ApiKeySummary> revoke(UUID organizationId, UUID id, String revokedByPrincipal) {
        return apiKeyRepository.findById(id)
                .filter(entity -> entity.getOrganizationId().equals(organizationId))
                .map(entity -> {
                    entity.setRevokedAt(Instant.now());
                    ApiKeySummary revoked = toSummary(apiKeyRepository.save(entity));
                    auditService.record(ActorType.USER, revokedByPrincipal, "REVOKE", "ApiKey", id,
                            null, objectMapper.valueToTree(revoked), null, null, organizationId, null, null);
                    return revoked;
                });
    }

    private static ApiKeySummary toSummary(ApiKeyEntity entity) {
        return new ApiKeySummary(
                entity.getId(),
                entity.getScope().name(),
                entity.getProvider() == null ? null : entity.getProvider().name(),
                entity.getName(),
                entity.getCreatedByPrincipal(),
                entity.getLastUsedAt(),
                entity.getRevokedAt());
    }
}
