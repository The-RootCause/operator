package com.platform.application.handoff;

import com.platform.application.audit.AuditService;
import com.platform.application.config.PlatformProperties;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.HandoffIntegrationEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.HandoffIntegrationRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * CRUD for per-project human-handoff integrations ({@code handoff_integrations}).
 *
 * <ul>
 *   <li>{@code baseUrl} must pass {@link HandoffUrlPolicy} (400 {@code field: baseUrl}).</li>
 *   <li>The bearer token is AES-GCM encrypted ({@link AesGcmCipher}) and never returned; on update
 *       {@code null} keeps it, {@code ""} clears it.</li>
 *   <li>The inbound webhook secret ({@code hsk_<43 url-safe chars>}) is generated server-side, returned
 *       exactly once by {@link #create} / {@link #rotateSecret}, stored encrypted (not hashed) so the
 *       webhook can verify Voiceflow-style HMAC signatures as well as a plain bearer.</li>
 *   <li>At most one enabled integration per project (400 {@code field: enabled}).</li>
 * </ul>
 * Every write is audited with the project's organization id.
 */
@Service
public class HandoffIntegrationService {

    public static final String WEBHOOK_PATH = "/handoff/webhook/custom";
    private static final String SECRET_PREFIX = "hsk_";
    private static final SecureRandom RANDOM = new SecureRandom();

    public record HandoffIntegrationInput(String name, String baseUrl, String bearerToken, String defaultQueueId,
                                          Boolean enabled) {
    }

    /** A created/rotated integration plus its inbound secret, shown once. */
    public record IssuedHandoffIntegration(HandoffIntegrationSummary summary, String inboundSecret) {
    }

    private final HandoffIntegrationRepository repository;
    private final ProjectRepository projectRepository;
    private final HandoffUrlPolicy urlPolicy;
    private final AesGcmCipher cipher;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final String publicBaseUrl;

    public HandoffIntegrationService(HandoffIntegrationRepository repository, ProjectRepository projectRepository,
                                     HandoffUrlPolicy urlPolicy, AesGcmCipher cipher, AuditService auditService,
                                     ObjectMapper objectMapper,
                                     PlatformProperties platformProperties) {
        this.repository = repository;
        this.projectRepository = projectRepository;
        this.urlPolicy = urlPolicy;
        this.cipher = cipher;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.publicBaseUrl = platformProperties.publicBaseUrlWithoutTrailingSlash();
    }

    public String webhookUrl() {
        return publicBaseUrl + WEBHOOK_PATH;
    }

    @Transactional(readOnly = true)
    public List<HandoffIntegrationSummary> list(UUID projectId) {
        return repository.findByProjectIdOrderByCreatedAtAsc(projectId).stream().map(this::toSummary).toList();
    }

    @Transactional(readOnly = true)
    public HandoffIntegrationSummary get(UUID projectId, UUID id) {
        return toSummary(require(projectId, id));
    }

    @Transactional
    public IssuedHandoffIntegration create(UUID projectId, HandoffIntegrationInput input, String actor) {
        ProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + projectId));
        String name = requireName(input.name());
        if (repository.existsByProjectIdAndName(projectId, name)) {
            throw new InvalidFieldException("name", "An integration named \"" + name + "\" already exists in this project.");
        }
        String baseUrl = urlPolicy.validateForSave(input.baseUrl());
        boolean enabled = input.enabled() == null || input.enabled();
        if (enabled) {
            requireNoOtherEnabled(projectId, null);
        }
        String secret = newSecret();
        Instant now = Instant.now();
        HandoffIntegrationEntity entity = HandoffIntegrationEntity.builder()
                .projectId(projectId)
                .name(name)
                .baseUrl(baseUrl)
                .bearerTokenEncrypted(blankToNull(input.bearerToken()) == null ? null : cipher.encryptToBase64(input.bearerToken().trim()))
                .inboundSecretEncrypted(cipher.encryptToBase64(secret))
                .inboundSecretPrefix(secret.substring(0, 10))
                .defaultQueueId(blankToNull(input.defaultQueueId()))
                .enabled(enabled)
                .createdBy(actor)
                .createdAt(now)
                .updatedAt(now)
                .build();
        entity = repository.save(entity);
        HandoffIntegrationSummary summary = toSummary(entity);
        audit(actor, "handoff_integration.create", entity.getId(), summary, project);
        return new IssuedHandoffIntegration(summary, secret);
    }

    @Transactional
    public HandoffIntegrationSummary update(UUID projectId, UUID id, HandoffIntegrationInput input, String actor) {
        HandoffIntegrationEntity entity = require(projectId, id);
        if (input.name() != null) {
            String name = requireName(input.name());
            if (!name.equals(entity.getName()) && repository.existsByProjectIdAndName(projectId, name)) {
                throw new InvalidFieldException("name", "An integration named \"" + name + "\" already exists in this project.");
            }
            entity.setName(name);
        }
        if (input.baseUrl() != null) {
            entity.setBaseUrl(urlPolicy.validateForSave(input.baseUrl()));
        }
        if (input.bearerToken() != null) {
            entity.setBearerTokenEncrypted(input.bearerToken().isBlank() ? null : cipher.encryptToBase64(input.bearerToken().trim()));
        }
        if (input.defaultQueueId() != null) {
            entity.setDefaultQueueId(blankToNull(input.defaultQueueId()));
        }
        if (input.enabled() != null) {
            if (input.enabled() && !entity.isEnabled()) {
                requireNoOtherEnabled(projectId, id);
            }
            entity.setEnabled(input.enabled());
        }
        entity.setUpdatedAt(Instant.now());
        HandoffIntegrationSummary summary = toSummary(repository.save(entity));
        audit(actor, "handoff_integration.update", id, summary, project(projectId));
        return summary;
    }

    @Transactional
    public IssuedHandoffIntegration rotateSecret(UUID projectId, UUID id, String actor) {
        HandoffIntegrationEntity entity = require(projectId, id);
        String secret = newSecret();
        entity.setInboundSecretEncrypted(cipher.encryptToBase64(secret));
        entity.setInboundSecretPrefix(secret.substring(0, 10));
        entity.setUpdatedAt(Instant.now());
        HandoffIntegrationSummary summary = toSummary(repository.save(entity));
        audit(actor, "handoff_integration.rotate_secret", id, summary, project(projectId));
        return new IssuedHandoffIntegration(summary, secret);
    }

    @Transactional
    public void delete(UUID projectId, UUID id, String actor) {
        HandoffIntegrationEntity entity = require(projectId, id);
        HandoffIntegrationSummary summary = toSummary(entity);
        repository.delete(entity);
        audit(actor, "handoff_integration.delete", id, summary, project(projectId));
    }

    /** The project's enabled integration, if any (what a handoff uses). */
    @Transactional(readOnly = true)
    public Optional<HandoffIntegrationEntity> enabledFor(UUID projectId) {
        return projectId == null ? Optional.empty() : repository.findFirstByProjectIdAndEnabledTrue(projectId);
    }

    /** Decrypted bearer token, or null. Never leaves the application layer. */
    String bearerToken(HandoffIntegrationEntity entity) {
        return entity.getBearerTokenEncrypted() == null ? null : cipher.decryptFromBase64(entity.getBearerTokenEncrypted());
    }

    /** Decrypted inbound secret (webhook verification only). */
    String inboundSecret(HandoffIntegrationEntity entity) {
        return cipher.decryptFromBase64(entity.getInboundSecretEncrypted());
    }

    HandoffIntegrationEntity require(UUID projectId, UUID id) {
        return repository.findById(id)
                .filter(entity -> entity.getProjectId().equals(projectId))
                .orElseThrow(() -> new NoSuchElementException("Handoff integration not found: " + id));
    }

    private void requireNoOtherEnabled(UUID projectId, UUID selfId) {
        repository.findFirstByProjectIdAndEnabledTrue(projectId)
                .filter(other -> !other.getId().equals(selfId))
                .ifPresent(other -> {
                    throw new InvalidFieldException("enabled", "Only one handoff integration can be enabled per project; disable \""
                            + other.getName() + "\" first.");
                });
    }

    private ProjectEntity project(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + projectId));
    }

    private void audit(String actor, String action, UUID id, HandoffIntegrationSummary summary, ProjectEntity project) {
        // Organization id resolved from the project (audit_log.organization_id is NOT NULL).
        auditService.record(ActorType.USER, actor, action, "handoff_integration", id, null,
                objectMapper.valueToTree(summary), null, null, project.getOrganizationId(), project.getId(), null);
    }

    HandoffIntegrationSummary toSummary(HandoffIntegrationEntity entity) {
        return new HandoffIntegrationSummary(entity.getId(), entity.getProjectId(), entity.getName(), entity.getBaseUrl(),
                entity.getBearerTokenEncrypted() != null, entity.getInboundSecretPrefix(), entity.getDefaultQueueId(),
                entity.isEnabled(), webhookUrl(), entity.getCreatedAt(), entity.getUpdatedAt());
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new InvalidFieldException("name", "Enter a name.");
        }
        String trimmed = name.trim();
        if (trimmed.length() > 200) {
            throw new InvalidFieldException("name", "The name is too long (max 200 characters).");
        }
        return trimmed;
    }

    private static String newSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return SECRET_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Summary as a map, for test results etc. */
    Map<String, Object> describe(HandoffIntegrationEntity entity) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("integrationId", entity.getId().toString());
        out.put("name", entity.getName());
        return out;
    }
}
