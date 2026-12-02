package com.platform.application.webhook;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.WebhookSubscriptionEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.WebhookSubscriptionRepository;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * CRUD over {@code webhook_subscriptions} — mirrors
 * {@code com.platform.application.environment.EnvironmentVariableService}'s shape (plain
 * environment-scoped entity, not git-synced; masking discipline for the secret column) and
 * {@code RuntimeApiKeyService}'s "shown once at creation" pattern for the plaintext secret,
 * except the secret here IS reversibly stored (AES-256-GCM, via {@link AesGcmCipher}, the same way
 * {@code environment_variables.value} is for {@code is_secret = true} rows) because
 * {@link WebhookAsyncDispatcher} needs the live plaintext to compute each delivery's HMAC
 * signature — never one-way-hashed like a runtime API key.
 */
@Service
public class WebhookSubscriptionQueryService {

    private static final String SECRET_PREFIX = "whsec_";
    private static final int SECRET_RANDOM_CHARS = 32;

    private final WebhookSubscriptionRepository webhookSubscriptionRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AesGcmCipher cipher;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final WebhookUrlPolicy urlPolicy;
    private final SecureRandom secureRandom = new SecureRandom();

    public WebhookSubscriptionQueryService(
            WebhookSubscriptionRepository webhookSubscriptionRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            AesGcmCipher cipher,
            AuditService auditService,
            ObjectMapper objectMapper,
            WebhookUrlPolicy urlPolicy) {
        this.urlPolicy = urlPolicy;
        this.webhookSubscriptionRepository = webhookSubscriptionRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.cipher = cipher;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public List<WebhookSubscriptionSummary> listByEnvironment(UUID environmentId) {
        return webhookSubscriptionRepository.findByEnvironmentId(environmentId).stream()
                .map(this::toSummary)
                .toList();
    }

    public Optional<WebhookSubscriptionSummary> get(UUID environmentId, UUID id) {
        return webhookSubscriptionRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(this::toSummary);
    }

    /** Generates a new {@code whsec_...} signing secret, returned in plaintext exactly once. */
    public CreatedWebhookSubscription create(
            UUID environmentId, String url, List<String> eventTypes, String actorPrincipal) {
        String vettedUrl = urlPolicy.validateForSave(url);
        validateEventTypes(eventTypes);
        String plaintextSecret = SECRET_PREFIX + randomUrlSafeChars(SECRET_RANDOM_CHARS);
        Instant now = Instant.now();
        WebhookSubscriptionEntity entity = WebhookSubscriptionEntity.builder()
                .environmentId(environmentId)
                .url(vettedUrl)
                .secret(cipher.encryptToBase64(plaintextSecret))
                .eventTypes(objectMapper.valueToTree(eventTypes))
                .enabled(true)
                .createdAt(now)
                .updatedAt(now)
                .build();
        WebhookSubscriptionSummary summary = toSummary(webhookSubscriptionRepository.save(entity));
        UUID[] orgAndProject = resolveOrgAndProject(environmentId);
        // Never audits the plaintext or encrypted secret - only the masked summary.
        auditService.record(ActorType.USER, actorPrincipal, "CREATE", "WebhookSubscription", summary.id(),
                null, objectMapper.valueToTree(summary), null, null, orgAndProject[0], orgAndProject[1], environmentId);
        return new CreatedWebhookSubscription(summary, plaintextSecret);
    }

    /** {@code url}/{@code eventTypes}/{@code enabled} (the secret is rotated by {@link #rotateSecret}).
     * A {@code null enabled} leaves the stored enabled flag unchanged; a {@code null url} keeps the
     * stored URL. The URL goes through {@link WebhookUrlPolicy#validateForSave} whenever it changes
     * or the endpoint ends up enabled - so a legacy row saved before URL validation existed can
     * still be <em>disabled</em>, but never re-enabled while it points somewhere blocked. */
    public Optional<WebhookSubscriptionSummary> update(
            UUID environmentId, UUID id, String url, List<String> eventTypes, Boolean enabled, String actorPrincipal) {
        validateEventTypes(eventTypes);
        return webhookSubscriptionRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(entity -> {
                    WebhookSubscriptionSummary before = toSummary(entity);
                    String nextUrl = url == null ? entity.getUrl() : url.trim();
                    boolean nextEnabled = enabled != null ? enabled : entity.isEnabled();
                    if (!nextUrl.equals(entity.getUrl()) || nextEnabled) {
                        nextUrl = urlPolicy.validateForSave(nextUrl);
                    }
                    entity.setUrl(nextUrl);
                    entity.setEventTypes(objectMapper.valueToTree(eventTypes));
                    if (enabled != null) {
                        entity.setEnabled(enabled);
                    }
                    entity.setUpdatedAt(Instant.now());
                    WebhookSubscriptionSummary after = toSummary(webhookSubscriptionRepository.save(entity));
                    UUID[] orgAndProject = resolveOrgAndProject(environmentId);
                    auditService.record(ActorType.USER, actorPrincipal, "UPDATE", "WebhookSubscription", id,
                            objectMapper.valueToTree(before), objectMapper.valueToTree(after), null, null,
                            orgAndProject[0], orgAndProject[1], environmentId);
                    return after;
                });
    }

    /**
     * Replaces the endpoint's signing secret with a fresh {@code whsec_...} value, returned in
     * plaintext exactly once (same discipline as {@link #create}). Deliveries are signed with the
     * new secret from the next event on; the old one stops verifying immediately. Empty when the
     * id doesn't exist in {@code environmentId}.
     */
    public Optional<CreatedWebhookSubscription> rotateSecret(UUID environmentId, UUID id, String actorPrincipal) {
        return webhookSubscriptionRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(entity -> {
                    String plaintextSecret = SECRET_PREFIX + randomUrlSafeChars(SECRET_RANDOM_CHARS);
                    entity.setSecret(cipher.encryptToBase64(plaintextSecret));
                    entity.setUpdatedAt(Instant.now());
                    WebhookSubscriptionSummary summary = toSummary(webhookSubscriptionRepository.save(entity));
                    UUID[] orgAndProject = resolveOrgAndProject(environmentId);
                    // Audits the masked summary only - never the plaintext or encrypted secret.
                    auditService.record(ActorType.USER, actorPrincipal, "ROTATE_SECRET", "WebhookSubscription", id,
                            null, objectMapper.valueToTree(summary), null, null,
                            orgAndProject[0], orgAndProject[1], environmentId);
                    return new CreatedWebhookSubscription(summary, plaintextSecret);
                });
    }

    /** Idempotent: deleting an already-absent (or wrong-environment) id is a no-op, not an error. */
    public void delete(UUID environmentId, UUID id, String actorPrincipal) {
        webhookSubscriptionRepository.findById(id)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .ifPresent(entity -> {
                    WebhookSubscriptionSummary before = toSummary(entity);
                    webhookSubscriptionRepository.deleteById(id);
                    UUID[] orgAndProject = resolveOrgAndProject(environmentId);
                    auditService.record(ActorType.USER, actorPrincipal, "DELETE", "WebhookSubscription", id,
                            objectMapper.valueToTree(before), null, null, null,
                            orgAndProject[0], orgAndProject[1], environmentId);
                });
    }

    /** A subscription matched to a live delivery: {@code decryptedSecret} is the real plaintext
     * signing secret, resolved only for {@link WebhookDeliveryService}'s internal use - never
     * exposed through any controller-facing type. */
    record WebhookSubscriberForDelivery(UUID id, String url, String decryptedSecret) {
    }

    /** <b>Internal use only</b>, called from {@link WebhookDeliveryService} - every enabled
     * subscription for {@code environmentId} whose {@code event_types} contains
     * {@code eventType}'s wire value, with its secret already decrypted to plaintext. */
    List<WebhookSubscriberForDelivery> findEnabledSubscribers(UUID environmentId, WebhookEventType eventType) {
        if (environmentId == null || eventType == null) {
            return List.of();
        }
        return webhookSubscriptionRepository.findByEnvironmentIdAndEnabledTrue(environmentId).stream()
                .filter(entity -> eventTypesOf(entity).contains(eventType.wireValue()))
                .map(entity -> new WebhookSubscriberForDelivery(
                        entity.getId(), entity.getUrl(), cipher.decryptFromBase64(entity.getSecret())))
                .toList();
    }

    private void validateEventTypes(List<String> eventTypes) {
        if (eventTypes == null || eventTypes.isEmpty()) {
            throw new InvalidFieldException("eventTypes", "Select at least one event.");
        }
        for (String eventType : eventTypes) {
            try {
                WebhookEventType.fromWireValue(eventType);
            } catch (IllegalArgumentException e) {
                throw new InvalidFieldException("eventTypes", e.getMessage());
            }
        }
    }

    private List<String> eventTypesOf(WebhookSubscriptionEntity entity) {
        if (entity.getEventTypes() == null) {
            return List.of();
        }
        return objectMapper.convertValue(entity.getEventTypes(), new TypeReference<List<String>>() { });
    }

    private String randomUrlSafeChars(int count) {
        byte[] buffer = new byte[count];
        secureRandom.nextBytes(buffer);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
        return encoded.substring(0, Math.min(count, encoded.length()));
    }

    /** {@code audit_log.organization_id} is NOT NULL; every environment-scoped mutation must
     * resolve it. Returns {@code [orgId, projectId]}, both null if the environment can't be
     * resolved (shouldn't happen - the controller already 404s first). */
    private UUID[] resolveOrgAndProject(UUID environmentId) {
        if (environmentId == null) {
            return new UUID[] {null, null};
        }
        return environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .flatMap(projectRepository::findById)
                .map(project -> new UUID[] {project.getOrganizationId(), project.getId()})
                .orElse(new UUID[] {null, null});
    }

    private WebhookSubscriptionSummary toSummary(WebhookSubscriptionEntity entity) {
        return new WebhookSubscriptionSummary(
                entity.getId(),
                entity.getEnvironmentId(),
                entity.getUrl(),
                eventTypesOf(entity),
                entity.isEnabled(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }
}
