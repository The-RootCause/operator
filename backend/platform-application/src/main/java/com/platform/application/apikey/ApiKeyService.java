package com.platform.application.apikey;

import com.platform.application.crypto.AesGcmCipher;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ApiKeyEntity;
import com.platform.persistence.jpa.entity.ApiKeyScope;
import com.platform.persistence.jpa.repository.ApiKeyRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * Encrypts/decrypts provider API keys and platform-issued keys stored in {@code api_keys.
 * encrypted_value}, using {@link AesGcmCipher} (AES-256-GCM with a key read from the
 * {@code API_KEY_ENCRYPTION_SECRET} environment variable).
 *
 * <p><b>{@code API_KEY_ENCRYPTION_SECRET}</b> — a base64-encoded 32-byte AES key (e.g.
 * {@code openssl rand -base64 32}). Not yet wired into {@code infra/docker-compose.yml}'s
 * {@code backend:} service; the coordinating session's {@code platform-bootstrap} pass needs to add
 * it there (and to any secrets-management story for a real deployment — this is a symmetric
 * data-encryption key, not a GitHub App/OAuth2 secret, so it doesn't belong in the {@code api_keys}
 * table's own threat model). The same secret/cipher is reused by
 * {@code com.platform.application.environment.EnvironmentVariableService} for {@code
 * environment_variables.value} on {@code is_secret = true} rows — see {@link AesGcmCipher}'s
 * javadoc.
 *
 * <p>No KMS/HSM integration in this pass — a single static key from the environment is adequate
 * for the bootstrap phase; rotating it would require re-encrypting every stored row, which is a
 * documented follow-up, not implemented here.
 */
@Component
public class ApiKeyService {

    private final ApiKeyRepository apiKeyRepository;
    private final AesGcmCipher cipher;

    public ApiKeyService(ApiKeyRepository apiKeyRepository, AesGcmCipher cipher) {
        this.apiKeyRepository = apiKeyRepository;
        this.cipher = cipher;
    }

    /** Decrypts and returns the plaintext value of the api key with the given id. */
    public String decrypt(UUID apiKeyId) {
        ApiKeyEntity entity = apiKeyRepository.findById(apiKeyId)
                .orElseThrow(() -> new IllegalArgumentException("No api key found with id " + apiKeyId));
        return cipher.decrypt(entity.getEncryptedValue());
    }

    /** Encrypts and stores a new api key row for an organization. */
    public UUID store(UUID orgId, ApiKeyScope scope, Provider provider, String name, String plaintextValue,
                       String createdByPrincipal) {
        byte[] encrypted = cipher.encrypt(plaintextValue);
        ApiKeyEntity entity = ApiKeyEntity.builder()
                .organizationId(orgId)
                .scope(scope)
                .provider(provider)
                .name(name)
                .encryptedValue(encrypted)
                .createdByPrincipal(createdByPrincipal)
                .build();
        return apiKeyRepository.save(entity).getId();
    }

    /** Marks the api key as used-just-now, for the {@code last_used_at} bookkeeping column. */
    public void markUsed(UUID apiKeyId) {
        apiKeyRepository.findById(apiKeyId).ifPresent(entity -> {
            entity.setLastUsedAt(Instant.now());
            apiKeyRepository.save(entity);
        });
    }
}
