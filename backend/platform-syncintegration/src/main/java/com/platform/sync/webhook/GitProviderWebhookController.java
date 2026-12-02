package com.platform.sync.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.GitProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;

/**
 * Push webhooks from Gitea ({@code POST /webhooks/gitea}) and GitLab ({@code POST /webhooks/gitlab}),
 * dispatched to the same provider-neutral {@link BranchSyncCoordinator} GitHub pushes go through.
 * No user session (the session chain permits {@code /webhooks/**}, and a stateless CSRF-free chain
 * covers it), but every delivery must carry a valid secret:
 *
 * <ul>
 *   <li>Gitea: {@code X-Gitea-Signature} = hex HMAC-SHA256 of the raw body; event in
 *   {@code X-Gitea-Event} ({@code push}); delivery id {@code X-Gitea-Delivery}.</li>
 *   <li>GitLab: {@code X-Gitlab-Token} = the shared secret token; event in {@code X-Gitlab-Event}
 *   ({@code Push Hook}); delivery id {@code X-Gitlab-Event-UUID}.</li>
 * </ul>
 *
 * <p>Which secrets to try is resolved from the repo the (still unverified) payload names, via
 * {@link GitWebhookSecretResolver}: every connected project's own secret plus the provider's
 * optional platform-wide one. The repo identity is only a lookup key; the constant-time comparison
 * is the authentication. Missing or invalid secret: 401. Verified non-push events (e.g. Gitea's
 * {@code create}/{@code delete}, GitLab's {@code Tag Push Hook}): 200, ignored.
 */
@RestController
public class GitProviderWebhookController {

    private static final Logger log = LoggerFactory.getLogger(GitProviderWebhookController.class);

    static final String GITEA_PUSH_EVENT = "push";
    static final String GITLAB_PUSH_EVENT = "Push Hook";

    private final ObjectMapper objectMapper;
    private final GitWebhookSecretResolver secretResolver;
    private final DeliveryDeduplicationPort deduplicationPort;
    private final BranchSyncCoordinator branchSyncCoordinator;

    public GitProviderWebhookController(ObjectMapper objectMapper,
                                        GitWebhookSecretResolver secretResolver,
                                        DeliveryDeduplicationPort deduplicationPort,
                                        BranchSyncCoordinator branchSyncCoordinator) {
        this.objectMapper = objectMapper;
        this.secretResolver = secretResolver;
        this.deduplicationPort = deduplicationPort;
        this.branchSyncCoordinator = branchSyncCoordinator;
    }

    @PostMapping("/webhooks/gitea")
    public ResponseEntity<Void> receiveGitea(
            @RequestHeader(value = "X-Gitea-Signature", required = false) String signature,
            @RequestHeader(value = "X-Gitea-Event", required = false) String eventType,
            @RequestHeader(value = "X-Gitea-Delivery", required = false) String deliveryId,
            @RequestBody(required = false) byte[] rawBody) {
        byte[] body = rawBody == null ? new byte[0] : rawBody;
        JsonNode root = readTreeOrNull(body);
        List<String> candidates = root == null ? candidates(GitProvider.GITEA, null) : ProviderPushPayloads.giteaRepo(root)
                .map(repo -> candidates(GitProvider.GITEA, repo))
                .orElseGet(() -> candidates(GitProvider.GITEA, null));
        if (!GitWebhookSecretVerifier.isValidGiteaSignature(body, signature, candidates)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!GITEA_PUSH_EVENT.equalsIgnoreCase(eventType) || root == null) {
            return ResponseEntity.ok().build();
        }
        if (isDuplicate("gitea:", deliveryId)) {
            return ResponseEntity.ok().build();
        }
        ProviderPushPayloads.giteaPush(root).ifPresent(branchSyncCoordinator::handlePush);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/webhooks/gitlab")
    public ResponseEntity<Void> receiveGitLab(
            @RequestHeader(value = "X-Gitlab-Token", required = false) String token,
            @RequestHeader(value = "X-Gitlab-Event", required = false) String eventType,
            @RequestHeader(value = "X-Gitlab-Event-UUID", required = false) String deliveryId,
            @RequestBody(required = false) byte[] rawBody) {
        byte[] body = rawBody == null ? new byte[0] : rawBody;
        JsonNode root = readTreeOrNull(body);
        List<String> candidates = root == null ? candidates(GitProvider.GITLAB, null) : ProviderPushPayloads.gitLabRepo(root)
                .map(repo -> candidates(GitProvider.GITLAB, repo))
                .orElseGet(() -> candidates(GitProvider.GITLAB, null));
        if (!GitWebhookSecretVerifier.isValidGitLabToken(token, candidates)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!GITLAB_PUSH_EVENT.equals(eventType) || root == null) {
            return ResponseEntity.ok().build();
        }
        if (isDuplicate("gitlab:", deliveryId)) {
            return ResponseEntity.ok().build();
        }
        ProviderPushPayloads.gitLabPush(root).ifPresent(branchSyncCoordinator::handlePush);
        return ResponseEntity.ok().build();
    }

    private List<String> candidates(GitProvider provider, ProviderPushPayloads.RepoIdentity repo) {
        try {
            return secretResolver.candidateSecrets(provider,
                    repo == null ? null : repo.owner(), repo == null ? null : repo.name());
        } catch (RuntimeException e) {
            // Never a 500 on an inbound webhook because a secret couldn't be loaded: fail closed.
            log.warn("Could not resolve {} webhook secrets: {}", provider, e.getMessage());
            return List.of();
        }
    }

    private boolean isDuplicate(String prefix, String deliveryId) {
        if (deliveryId == null || deliveryId.isBlank()) {
            return false;
        }
        String key = prefix + deliveryId;
        return deduplicationPort.isDuplicateDelivery(key.length() > 100 ? key.substring(0, 100) : key);
    }

    private JsonNode readTreeOrNull(byte[] body) {
        try {
            return Optional.ofNullable(objectMapper.readTree(body)).filter(JsonNode::isObject).orElse(null);
        } catch (Exception malformed) {
            return null;
        }
    }
}
