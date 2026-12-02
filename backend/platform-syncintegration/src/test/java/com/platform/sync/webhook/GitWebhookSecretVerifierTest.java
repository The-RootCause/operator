package com.platform.sync.webhook;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GitWebhookSecretVerifierTest {

    private static final byte[] BODY = "{\"ref\":\"refs/heads/main\"}".getBytes(StandardCharsets.UTF_8);
    private static final String SECRET = "test-secret";

    // ---- Gitea: hex HMAC-SHA256 of the raw body ----

    @Test
    void giteaValidSignatureIsAccepted() {
        String signature = GitWebhookSecretVerifier.giteaSignature(BODY, SECRET);
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, signature, List.of(SECRET))).isTrue();
        // uppercase hex is the same signature
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, signature.toUpperCase(), List.of(SECRET))).isTrue();
    }

    @Test
    void giteaSignatureMatchingAnyCandidateIsAccepted() {
        String signature = GitWebhookSecretVerifier.giteaSignature(BODY, SECRET);
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(
                BODY, signature, List.of("other-test-secret", SECRET))).isTrue();
    }

    @Test
    void giteaWrongSecretTamperedBodyOrMalformedSignatureIsRejected() {
        String signature = GitWebhookSecretVerifier.giteaSignature(BODY, SECRET);
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, signature, List.of("wrong-test-secret"))).isFalse();
        byte[] tampered = "{\"ref\":\"refs/heads/evil\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(tampered, signature, List.of(SECRET))).isFalse();
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, "not-hex", List.of(SECRET))).isFalse();
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, "sha256=" + signature, List.of(SECRET))).isFalse();
    }

    @Test
    void giteaMissingSignatureOrNoCandidatesIsRejected() {
        String signature = GitWebhookSecretVerifier.giteaSignature(BODY, SECRET);
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, null, List.of(SECRET))).isFalse();
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, "", List.of(SECRET))).isFalse();
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, signature, List.of())).isFalse();
        // an empty configured secret never matches (HMAC with an empty key would otherwise be forgeable)
        String emptyKeySignature = "0".repeat(64);
        assertThat(GitWebhookSecretVerifier.isValidGiteaSignature(BODY, emptyKeySignature, List.of(""))).isFalse();
    }

    // ---- GitLab: shared token ----

    @Test
    void gitLabMatchingTokenIsAccepted() {
        assertThat(GitWebhookSecretVerifier.isValidGitLabToken(SECRET, List.of(SECRET))).isTrue();
        assertThat(GitWebhookSecretVerifier.isValidGitLabToken(SECRET, List.of("other-test-secret", SECRET))).isTrue();
    }

    @Test
    void gitLabWrongTokenIsRejected() {
        assertThat(GitWebhookSecretVerifier.isValidGitLabToken("wrong-test-secret", List.of(SECRET))).isFalse();
        assertThat(GitWebhookSecretVerifier.isValidGitLabToken(SECRET + "x", List.of(SECRET))).isFalse();
    }

    @Test
    void gitLabMissingTokenOrNoCandidatesIsRejected() {
        assertThat(GitWebhookSecretVerifier.isValidGitLabToken(null, List.of(SECRET))).isFalse();
        assertThat(GitWebhookSecretVerifier.isValidGitLabToken("", List.of(SECRET))).isFalse();
        assertThat(GitWebhookSecretVerifier.isValidGitLabToken(SECRET, List.of())).isFalse();
        assertThat(GitWebhookSecretVerifier.isValidGitLabToken("", List.of(""))).isFalse();
    }
}
