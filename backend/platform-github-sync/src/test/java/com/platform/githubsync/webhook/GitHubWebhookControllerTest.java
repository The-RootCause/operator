package com.platform.githubsync.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.githubsync.app.GitHubAppCredentials;
import com.platform.githubsync.app.GitHubAppCredentialsProvider;
import com.platform.githubsync.app.GitHubInstallationResolver;
import com.platform.sync.webhook.DeliveryDeduplicationPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Locks in {@link GitHubWebhookController}'s webhook-secret resolution: an installation id in the
 * (not-yet-trusted) payload picks which organization's secret to try first, with the platform
 * default as a second attempt / the only attempt when no org resolves. See the controller's own
 * class javadoc for the full "why this is safe" reasoning this test is verifying in practice.
 */
class GitHubWebhookControllerTest {

    private static final String PLATFORM_DEFAULT_SECRET = "platform-default-secret";
    private static final String ORG_SECRET = "org-acme-secret";
    private static final UUID KNOWN_ORG_ID = UUID.randomUUID();
    private static final long KNOWN_INSTALLATION_ID = 4242L;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void acceptsDeliverySignedWithResolvedOrgsOwnSecret() {
        GitHubWebhookController controller = controller();
        byte[] body = payloadWithInstallationId(KNOWN_INSTALLATION_ID);
        String signature = sign(body, ORG_SECRET);

        ResponseEntity<Void> response = controller.receive(signature, "delivery-1", "ping", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void fallsBackToPlatformDefaultSecretWhenInstallationIdUnresolvable() {
        GitHubWebhookController controller = controller();
        byte[] body = payloadWithInstallationId(999_999L); // not in the resolver's known map
        String signature = sign(body, PLATFORM_DEFAULT_SECRET);

        ResponseEntity<Void> response = controller.receive(signature, "delivery-2", "ping", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void fallsBackToPlatformDefaultSecretWhenNoInstallationIdInPayload() {
        GitHubWebhookController controller = controller();
        byte[] body = "{\"zen\":\"design for failure\"}".getBytes(StandardCharsets.UTF_8);
        String signature = sign(body, PLATFORM_DEFAULT_SECRET);

        ResponseEntity<Void> response = controller.receive(signature, "delivery-3", "ping", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void secondAttemptAgainstPlatformDefaultSucceedsWhenOrgSecretDoesntMatch() {
        // The installation resolves to a known org, but this particular delivery was actually
        // signed with the platform-wide default secret (e.g. drift/misconfiguration) -- the
        // second verification attempt must still accept it.
        GitHubWebhookController controller = controller();
        byte[] body = payloadWithInstallationId(KNOWN_INSTALLATION_ID);
        String signature = sign(body, PLATFORM_DEFAULT_SECRET);

        ResponseEntity<Void> response = controller.receive(signature, "delivery-4", "ping", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void rejectsDeliverySignedWithNeitherSecret() {
        GitHubWebhookController controller = controller();
        byte[] body = payloadWithInstallationId(KNOWN_INSTALLATION_ID);
        String signature = sign(body, "some-attackers-guess");

        ResponseEntity<Void> response = controller.receive(signature, "delivery-5", "ping", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void rejectsMissingSignatureHeaderEntirely() {
        GitHubWebhookController controller = controller();
        byte[] body = payloadWithInstallationId(KNOWN_INSTALLATION_ID);

        ResponseEntity<Void> response = controller.receive(null, "delivery-6", "ping", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void malformedJsonBodyDoesNotThrowAndFallsBackToPlatformDefault() {
        GitHubWebhookController controller = controller();
        byte[] body = "not even json".getBytes(StandardCharsets.UTF_8);
        String signature = sign(body, PLATFORM_DEFAULT_SECRET);

        ResponseEntity<Void> response = controller.receive(signature, "delivery-7", "ping", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private GitHubWebhookController controller() {
        WebhookSignatureVerifier signatureVerifier = new WebhookSignatureVerifier();
        GitHubAppCredentialsProvider credentialsProvider = organizationId ->
                organizationId != null && organizationId.equals(KNOWN_ORG_ID)
                        ? new GitHubAppCredentials("app-id", "pem", ORG_SECRET)
                        : new GitHubAppCredentials("app-id", "pem", PLATFORM_DEFAULT_SECRET);
        GitHubInstallationResolver installationResolver = new GitHubInstallationResolver() {
            @Override
            public Optional<InstallationLookup> resolve(String repoOwner, String repoName) {
                return Optional.empty();
            }

            @Override
            public Optional<UUID> findOrganizationIdByInstallationId(long installationId) {
                return installationId == KNOWN_INSTALLATION_ID ? Optional.of(KNOWN_ORG_ID) : Optional.empty();
            }
        };
        DeliveryDeduplicationPort deduplicationPort = deliveryId -> false;
        return new GitHubWebhookController(
                signatureVerifier, credentialsProvider, installationResolver, objectMapper, deduplicationPort,
                new PushEventHandler(objectMapper, null),
                new PullRequestEventHandler(objectMapper, event -> { }),
                new PullRequestReviewEventHandler(objectMapper, event -> { }));
    }

    private static byte[] payloadWithInstallationId(long installationId) {
        return ("{\"installation\":{\"id\":" + installationId + "}}").getBytes(StandardCharsets.UTF_8);
    }

    private static String sign(byte[] payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] computed = mac.doFinal(payload);
            return "sha256=" + HexFormat.of().formatHex(computed);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
