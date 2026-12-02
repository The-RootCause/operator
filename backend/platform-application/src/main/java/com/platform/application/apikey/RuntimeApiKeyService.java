package com.platform.application.apikey;

import com.platform.persistence.jpa.entity.RuntimeApiKeyEntity;
import com.platform.persistence.jpa.repository.RuntimeApiKeyRepository;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Generates, hashes, and verifies runtime API keys - the customer-facing keys that authenticate
 * inbound calls to the Voiceflow-compatible {@code /v1/stable/conversation/{userId}} endpoint.
 *
 * <p><b>Security model, deliberately different from {@link ApiKeyService}</b>: {@link ApiKeyService}
 * stores OUTBOUND provider keys (OpenAI/Anthropic/etc.) reversibly encrypted, because this platform
 * needs to decrypt them again to make outbound calls. A runtime API key is the opposite direction -
 * this platform only ever needs to verify a presented secret against what it stored, never recover
 * the plaintext - so it is hashed one-way (SHA-256) exactly the way GitHub/Stripe/etc. handle their
 * own API keys. The plaintext secret ({@code rtk_live_<32 url-safe chars>}) is generated here,
 * returned to the caller exactly once (at creation), and never stored - only {@code keyPrefix}
 * (shown in a management UI for identification, e.g. Stripe's {@code sk_live_XXXX...} pattern) and
 * {@code keyHash} persist.
 */
@Component
public class RuntimeApiKeyService {

    private static final String SECRET_PREFIX = "rtk_live_";
    private static final int SECRET_RANDOM_CHARS = 32;
    private static final int SHOWN_PREFIX_LENGTH = 12; // "rtk_live_" + 3 random chars, enough to tell keys apart in a list

    private final RuntimeApiKeyRepository runtimeApiKeyRepository;
    private final RuntimeApiKeyUsageTracker usageTracker;
    private final SecureRandom secureRandom = new SecureRandom();

    public RuntimeApiKeyService(RuntimeApiKeyRepository runtimeApiKeyRepository, RuntimeApiKeyUsageTracker usageTracker) {
        this.runtimeApiKeyRepository = runtimeApiKeyRepository;
        this.usageTracker = usageTracker;
    }

    /** A newly issued key's plaintext secret - shown to the caller exactly once, never persisted. */
    public record IssuedKey(UUID id, String plaintextValue, String keyPrefix) {
    }

    /** Generates a new runtime API key for {@code projectId}, storing only its prefix + hash. */
    public IssuedKey issue(UUID projectId, String name) {
        String secret = SECRET_PREFIX + randomUrlSafeChars(SECRET_RANDOM_CHARS);
        String prefix = secret.substring(0, Math.min(secret.length(), SHOWN_PREFIX_LENGTH));
        RuntimeApiKeyEntity entity = RuntimeApiKeyEntity.builder()
                .projectId(projectId)
                .name(name)
                .keyPrefix(prefix)
                .keyHash(sha256Hex(secret))
                .createdAt(Instant.now())
                .build();
        entity = runtimeApiKeyRepository.save(entity);
        return new IssuedKey(entity.getId(), secret, prefix);
    }

    /**
     * Validates a presented bearer token against stored key hashes. Empty if the token is
     * malformed/unknown, or belongs to a revoked key - callers (the {@code /v1/stable/**} security
     * filter) must treat both cases identically as a clean 401, never leaking which one occurred.
     *
     * <p>Every runtime-key check (the {@code /state/**} filter, {@code /v4/sessions} creation and
     * Socket.IO {@code client.start}) goes through here, so a successful match also records
     * {@code lastUsedAt} via {@link RuntimeApiKeyUsageTracker} (throttled, never throws).
     */
    public Optional<RuntimeApiKeyPrincipal> authenticate(String presentedToken) {
        if (presentedToken == null || presentedToken.isBlank()) {
            return Optional.empty();
        }
        return runtimeApiKeyRepository.findByKeyHash(sha256Hex(presentedToken))
                .filter(entity -> entity.getRevokedAt() == null)
                .map(entity -> {
                    usageTracker.recordUse(entity.getId());
                    return new RuntimeApiKeyPrincipal(entity.getProjectId(), entity.getId(), entity.getKeyPrefix());
                });
    }

    /** Marks a key revoked, scoped to {@code projectId} so one project can't revoke another's key
     * by guessing its id. Empty if no such (non-revoked-or-not) key exists in that project. */
    public Optional<RuntimeApiKeyEntity> revoke(UUID projectId, UUID keyId) {
        return runtimeApiKeyRepository.findById(keyId)
                .filter(entity -> entity.getProjectId().equals(projectId))
                .map(entity -> {
                    entity.setRevokedAt(Instant.now());
                    return runtimeApiKeyRepository.save(entity);
                });
    }

    private String randomUrlSafeChars(int count) {
        // Base64url-encode enough random bytes to yield at least `count` characters, then trim -
        // simpler than hand-rolling an alphabet sampler, and still cryptographically random.
        byte[] buffer = new byte[count];
        secureRandom.nextBytes(buffer);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
        return encoded.substring(0, Math.min(count, encoded.length()));
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is a mandatory JDK algorithm (JLS/JCA spec) - this can't actually happen.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
