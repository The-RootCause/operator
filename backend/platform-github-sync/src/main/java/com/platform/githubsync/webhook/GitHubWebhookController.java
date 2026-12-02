package com.platform.githubsync.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.githubsync.app.GitHubAppCredentialsProvider;
import com.platform.githubsync.app.GitHubInstallationResolver;
import com.platform.sync.webhook.DeliveryDeduplicationPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Single ingestion point for GitHub App webhook deliveries. The signature is verified against the
 * raw request body BEFORE any JSON parsing/processing of its *content* happens; a failed check
 * returns 401 immediately.
 *
 * <p><b>Webhook secret resolution (org-scoped GitHub Apps).</b> Now that an organization can
 * configure its own GitHub App (its own App id/private key/webhook secret — see {@code
 * OrgAwareGitHubAppCredentialsProvider}), a single platform-wide webhook secret is no longer
 * necessarily correct: a delivery from an org's own App is signed with *that org's* webhook
 * secret, not the platform default's. But which secret to verify against depends on which
 * org/App the delivery is even for — and that can only be determined from the payload itself,
 * which we can't trust yet, because trusting it is exactly what signature verification exists to
 * establish. This is the real chicken-and-egg problem the task singled out.
 *
 * <p>The resolution: GitHub's own webhook payload shape carries an {@code installation.id} field
 * on essentially every App-webhook delivery. We read <em>only</em> that one integer field out of
 * the raw, still-unverified body — via {@link GitHubInstallationResolver#findOrganizationIdByInstallationId},
 * the same {@code projects.github_installation_id} lookup {@code GitHubClientFactory} already uses
 * on the outbound side — to pick *which secret to attempt HMAC verification with*. This is safe
 * precisely because an installation id is not being trusted as authenticated data: it is used only
 * as a lookup key to select a candidate secret, and the HMAC comparison that follows is the actual
 * cryptographic authentication step. An attacker who forges a body with someone else's real
 * installation id gains nothing — the HMAC check still fails unless they also know that
 * organization's real webhook secret, at which point they could have just used that secret
 * directly. Worst case if the id is garbage/absent/unresolvable: we simply fall through to trying
 * the platform-wide default secret, same as before this feature existed.
 *
 * <p>To handle the case where the org resolved but its App's secret still doesn't match (e.g. an
 * org whose installation predates having configured its own App, or any other drift), a second
 * verification attempt is made against the platform-wide default secret before giving up — trying
 * multiple real HMAC comparisons before rejecting doesn't weaken the check (each attempt is still
 * a full, constant-time cryptographic comparison against a real candidate secret); it only widens
 * which legitimately-configured secret is accepted.
 */
@RestController
@RequestMapping("/webhooks/github")
public class GitHubWebhookController {

    private final WebhookSignatureVerifier signatureVerifier;
    private final GitHubAppCredentialsProvider credentialsProvider;
    private final GitHubInstallationResolver installationResolver;
    private final ObjectMapper objectMapper;
    private final DeliveryDeduplicationPort deduplicationPort;
    private final PushEventHandler pushEventHandler;
    private final PullRequestEventHandler pullRequestEventHandler;
    private final PullRequestReviewEventHandler pullRequestReviewEventHandler;

    public GitHubWebhookController(WebhookSignatureVerifier signatureVerifier,
                                    GitHubAppCredentialsProvider credentialsProvider,
                                    GitHubInstallationResolver installationResolver,
                                    ObjectMapper objectMapper,
                                    DeliveryDeduplicationPort deduplicationPort,
                                    PushEventHandler pushEventHandler,
                                    PullRequestEventHandler pullRequestEventHandler,
                                    PullRequestReviewEventHandler pullRequestReviewEventHandler) {
        this.signatureVerifier = signatureVerifier;
        this.credentialsProvider = credentialsProvider;
        this.installationResolver = installationResolver;
        this.objectMapper = objectMapper;
        this.deduplicationPort = deduplicationPort;
        this.pushEventHandler = pushEventHandler;
        this.pullRequestEventHandler = pullRequestEventHandler;
        this.pullRequestReviewEventHandler = pullRequestReviewEventHandler;
    }

    @PostMapping
    public ResponseEntity<Void> receive(
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signatureHeader,
            @RequestHeader(value = "X-GitHub-Delivery", required = false) String deliveryId,
            @RequestHeader(value = "X-GitHub-Event", required = false) String eventType,
            @RequestBody byte[] rawBody) {

        if (!isSignatureValid(rawBody, signatureHeader)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        if (deliveryId != null && deduplicationPort.isDuplicateDelivery(deliveryId)) {
            return ResponseEntity.ok().build();
        }

        String payload = new String(rawBody, StandardCharsets.UTF_8);
        if (eventType != null) {
            switch (eventType) {
                case "push" -> pushEventHandler.handle(payload);
                case "pull_request" -> pullRequestEventHandler.handle(payload);
                case "pull_request_review" -> pullRequestReviewEventHandler.handle(payload);
                case "ping" -> { /* App/webhook connectivity check; nothing to do */ }
                default -> { /* unhandled event type; acknowledge without processing */ }
            }
        }

        return ResponseEntity.ok().build();
    }

    /** See class javadoc for the full "which secret to verify against" reasoning. */
    private boolean isSignatureValid(byte[] rawBody, String signatureHeader) {
        try {
            UUID organizationId = resolveOrganizationIdFromUnverifiedPayload(rawBody);
            String candidateSecret = credentialsProvider.load(organizationId).webhookSecret();
            if (signatureVerifier.isValid(rawBody, signatureHeader, candidateSecret)) {
                return true;
            }
            // Only worth a second attempt if the first one used something other than the
            // platform-wide default (organizationId == null already resolves straight to it).
            if (organizationId != null) {
                String platformDefaultSecret = credentialsProvider.load(null).webhookSecret();
                if (signatureVerifier.isValid(rawBody, signatureHeader, platformDefaultSecret)) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException credentialsUnavailable) {
            // A misconfigured/missing secret (e.g. no env vars set and no org config either) must
            // never surface as a 500 to an inbound webhook request — fail closed as "unverified".
            return false;
        }
    }

    /**
     * Best-effort extraction of the {@code installation.id} field from the raw, not-yet-verified
     * request body, resolved to an organization id. Never throws — any parse failure or
     * unresolvable id is treated identically to "no organization context", which simply falls
     * through to the platform-wide default secret.
     */
    private UUID resolveOrganizationIdFromUnverifiedPayload(byte[] rawBody) {
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            JsonNode installationId = root.path("installation").path("id");
            if (!installationId.isIntegralNumber()) {
                return null;
            }
            return installationResolver.findOrganizationIdByInstallationId(installationId.asLong())
                    .orElse(null);
        } catch (Exception malformedOrMissing) {
            return null;
        }
    }
}
