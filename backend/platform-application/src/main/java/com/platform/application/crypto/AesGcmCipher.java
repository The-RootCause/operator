package com.platform.application.crypto;

import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM encrypt/decrypt, using a key read from the {@code API_KEY_ENCRYPTION_SECRET}
 * environment variable — extracted out of {@code com.platform.application.apikey.ApiKeyService}
 * (which now delegates here) so a second table needing reversible encryption
 * ({@code environment_variables.value} for {@code is_secret = true} rows, via
 * {@code com.platform.application.environment.EnvironmentVariableService}) reuses the exact same
 * cipher/format/secret rather than inventing a second encryption scheme. See
 * {@code ApiKeyService}'s (pre-extraction) javadoc for the full rationale on the env var and the
 * lack of KMS/HSM integration in this pass — both still apply verbatim.
 */
@Component
public class AesGcmCipher {

    private static final String ENV_VAR = "API_KEY_ENCRYPTION_SECRET";
    private static final String AES = "AES";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final int GCM_IV_LENGTH_BYTES = 12;

    private final SecureRandom secureRandom = new SecureRandom();

    /** Encrypts {@code plaintext}, returning {@code iv || ciphertext} (the GCM auth tag is already
     * appended to the ciphertext by the JCE provider). */
    public byte[] encrypt(String plaintext) {
        try {
            byte[] iv = new byte[GCM_IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(), new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(iv.length + ciphertext.length).put(iv).put(ciphertext).array();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt value", e);
        }
    }

    /** Decrypts a byte array previously produced by {@link #encrypt}. */
    public String decrypt(byte[] stored) {
        try {
            ByteBuffer buffer = ByteBuffer.wrap(stored);
            byte[] iv = new byte[GCM_IV_LENGTH_BYTES];
            buffer.get(iv);
            byte[] ciphertext = new byte[buffer.remaining()];
            buffer.get(ciphertext);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to decrypt value", e);
        }
    }

    /** {@link #encrypt}, then base64-encodes the result — for callers (e.g. {@code
     * environment_variables.value}) storing into a {@code text} column instead of {@code bytea}. */
    public String encryptToBase64(String plaintext) {
        return Base64.getEncoder().encodeToString(encrypt(plaintext));
    }

    /** The inverse of {@link #encryptToBase64}. */
    public String decryptFromBase64(String base64) {
        return decrypt(Base64.getDecoder().decode(base64));
    }

    private SecretKeySpec secretKey() {
        String secret = System.getenv(ENV_VAR);
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("Missing required environment variable: " + ENV_VAR
                    + " (base64-encoded 32-byte AES key, e.g. `openssl rand -base64 32`)");
        }
        byte[] keyBytes = Base64.getDecoder().decode(secret);
        if (keyBytes.length != 32) {
            throw new IllegalStateException(ENV_VAR + " must decode to exactly 32 bytes for AES-256, got "
                    + keyBytes.length);
        }
        return new SecretKeySpec(keyBytes, AES);
    }
}
