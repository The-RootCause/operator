package com.platform.sync.webhook;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/**
 * Secret checks for inbound Gitea and GitLab push webhooks. Every comparison is constant-time
 * ({@link MessageDigest#isEqual}), never {@link String#equals}; secrets are never logged.
 *
 * <ul>
 *   <li><b>Gitea</b>: {@code X-Gitea-Signature} is the lowercase hex HMAC-SHA256 of the raw request
 *   body keyed with the hook's secret (no {@code sha256=} prefix, unlike GitHub).</li>
 *   <li><b>GitLab</b>: {@code X-Gitlab-Token} is the hook's secret token sent verbatim.</li>
 * </ul>
 */
public final class GitWebhookSecretVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private GitWebhookSecretVerifier() {
    }

    /** True if {@code signatureHeader} is a valid Gitea signature of {@code body} under any candidate secret. */
    public static boolean isValidGiteaSignature(byte[] body, String signatureHeader, List<String> candidateSecrets) {
        if (signatureHeader == null || signatureHeader.isBlank() || candidateSecrets == null) {
            return false;
        }
        byte[] presented;
        try {
            presented = HexFormat.of().parseHex(signatureHeader.trim().toLowerCase());
        } catch (IllegalArgumentException malformedHex) {
            return false;
        }
        boolean valid = false;
        for (String secret : candidateSecrets) {
            if (secret == null || secret.isEmpty()) {
                continue;
            }
            // No early exit: every candidate is checked so timing doesn't reveal which one matched.
            valid |= MessageDigest.isEqual(hmacSha256(body, secret), presented);
        }
        return valid;
    }

    /** True if {@code tokenHeader} equals any candidate secret (constant-time per candidate). */
    public static boolean isValidGitLabToken(String tokenHeader, List<String> candidateSecrets) {
        if (tokenHeader == null || tokenHeader.isEmpty() || candidateSecrets == null) {
            return false;
        }
        byte[] presented = tokenHeader.getBytes(StandardCharsets.UTF_8);
        boolean valid = false;
        for (String secret : candidateSecrets) {
            if (secret == null || secret.isEmpty()) {
                continue;
            }
            valid |= MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8), presented);
        }
        return valid;
    }

    /** Lowercase hex HMAC-SHA256, the exact value Gitea puts in {@code X-Gitea-Signature}. */
    public static String giteaSignature(byte[] body, String secret) {
        return HexFormat.of().formatHex(hmacSha256(body, secret));
    }

    private static byte[] hmacSha256(byte[] payload, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return mac.doFinal(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 for webhook signature verification", e);
        }
    }
}
