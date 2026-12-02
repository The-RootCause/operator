package com.platform.api.controller;

import com.platform.api.web.NotFound;
import org.springframework.security.access.prepost.PreAuthorize;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.webhook.CreatedWebhookSubscription;
import com.platform.application.webhook.WebhookSubscriptionQueryService;
import com.platform.application.webhook.WebhookSubscriptionSummary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * CRUD over an environment's {@code webhook_subscriptions} - outbound webhook subscriptions that
 * notify an external HTTP endpoint about conversation lifecycle events. Mirrors {@link
 * EnvironmentVariableController}'s shape for an environment-scoped, plain (non-git-synced)
 * resource. Ignore {@code SecurityConfig}'s javadoc mention of "a webhook with its own HMAC auth"
 * - that's about a different, INBOUND webhook feature; these endpoints are outbound-only and use
 * the same normal session-cookie authentication as everything else under {@code /api/v1/**}.
 *
 * <p>The plaintext signing secret is only ever present in {@link #create}'s response - see
 * {@link WebhookSubscriptionQueryService}'s javadoc for the full masking discipline.
 */
@RestController
public class WebhookController {

    private final WebhookSubscriptionQueryService webhookSubscriptionQueryService;

    public WebhookController(WebhookSubscriptionQueryService webhookSubscriptionQueryService) {
        this.webhookSubscriptionQueryService = webhookSubscriptionQueryService;
    }

    @GetMapping("/api/v1/environments/{envId}/webhooks")
    public List<WebhookSubscriptionSummary> list(@PathVariable UUID envId) {
        return webhookSubscriptionQueryService.listByEnvironment(envId);
    }

    @GetMapping("/api/v1/environments/{envId}/webhooks/{id}")
    public ResponseEntity<WebhookSubscriptionSummary> get(@PathVariable UUID envId, @PathVariable UUID id) {
        return webhookSubscriptionQueryService.get(envId, id)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> NotFound.of("Webhook", id));
    }

    public record CreateWebhookRequest(String url, List<String> eventTypes) {
    }

    public record UpdateWebhookRequest(String url, List<String> eventTypes, Boolean enabled) {
    }

    /** The plaintext {@code secret} shown here is never returned by any other endpoint. */
    public record CreatedWebhookSubscriptionResponse(WebhookSubscriptionSummary summary, String secret) {
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/environments/{envId}/webhooks")
    public ResponseEntity<CreatedWebhookSubscriptionResponse> create(
            @PathVariable UUID envId, @RequestBody CreateWebhookRequest request, Authentication authentication) {
        CreatedWebhookSubscription created = webhookSubscriptionQueryService.create(
                envId, request.url(), request.eventTypes(), AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new CreatedWebhookSubscriptionResponse(created.summary(), created.secret()));
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PutMapping("/api/v1/environments/{envId}/webhooks/{id}")
    public ResponseEntity<WebhookSubscriptionSummary> update(
            @PathVariable UUID envId, @PathVariable UUID id, @RequestBody UpdateWebhookRequest request,
            Authentication authentication) {
        return webhookSubscriptionQueryService.update(
                        envId, id, request.url(), request.eventTypes(), request.enabled(),
                        AuthenticatedPrincipals.principalId(authentication))
                .map(ResponseEntity::ok)
                .orElseThrow(() -> NotFound.of("Webhook", id));
    }

    /**
     * Issues a new signing secret for one endpoint; like {@link #create}, this response is the only
     * place the plaintext ever appears. The previous secret stops verifying immediately.
     */
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/environments/{envId}/webhooks/{id}/rotate-secret")
    public ResponseEntity<CreatedWebhookSubscriptionResponse> rotateSecret(
            @PathVariable UUID envId, @PathVariable UUID id, Authentication authentication) {
        return webhookSubscriptionQueryService.rotateSecret(envId, id, AuthenticatedPrincipals.principalId(authentication))
                .map(rotated -> ResponseEntity.ok(new CreatedWebhookSubscriptionResponse(rotated.summary(), rotated.secret())))
                .orElseThrow(() -> NotFound.of("Webhook", id));
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @DeleteMapping("/api/v1/environments/{envId}/webhooks/{id}")
    public ResponseEntity<Void> delete(
            @PathVariable UUID envId, @PathVariable UUID id, Authentication authentication) {
        webhookSubscriptionQueryService.delete(envId, id, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.noContent().build();
    }
}
