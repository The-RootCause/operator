package com.platform.application.org;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.githubsync.app.EnvGitHubAppCredentialsProvider;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.OrgGitHubAppConfigEntity;
import com.platform.persistence.jpa.repository.OrgGitHubAppConfigRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Masked CRUD over an organization's own {@code org_github_app_configs} row, backing {@code
 * GET/PUT /api/v1/orgs/{orgId}/github-app-config}. Mirrors {@link
 * EnvironmentVariableService}'s masking + update-semantics discipline: {@link
 * #get}/{@link #upsert} never return the real private key PEM or webhook secret, only whether one
 * is configured ({@link GitHubAppConfigSummary#hasPrivateKey}/{@link
 * GitHubAppConfigSummary#hasWebhookSecret}).
 *
 * <p><b>Update semantics.</b> {@link #upsert} treats {@code null}/blank {@code privateKeyPem} or
 * {@code webhookSecret} as "leave the currently stored value unchanged" — necessary because a
 * frontend "reconfigure" flow can never re-submit a secret it was never shown. Both are required
 * the first time an organization configures its App (there is nothing to "leave unchanged" yet);
 * {@code appId} is never masked (it isn't secret) and is always required.
 *
 * <p>This is the controller-facing, masked half of this table's story; {@code
 * OrgAwareGitHubAppCredentialsProvider} (in {@code github/}) is the separate, internal,
 * decrypting half that real GitHub API calls actually authenticate through — kept as two classes
 * because they serve genuinely different callers (a REST response vs. an internal credentials
 * port) even though both read the same repository.
 */
@Service
public class GitHubAppConfigService {

    private final OrgGitHubAppConfigRepository repository;
    private final AesGcmCipher cipher;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public GitHubAppConfigService(
            OrgGitHubAppConfigRepository repository, AesGcmCipher cipher,
            AuditService auditService, ObjectMapper objectMapper) {
        this.repository = repository;
        this.cipher = cipher;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** The org's config, or {@link GitHubAppConfigSummary#notConfigured} when it has none (never empty). */
    public GitHubAppConfigSummary get(UUID organizationId) {
        return repository.findByOrganizationId(organizationId)
                .map(GitHubAppConfigService::toSummary)
                .orElseGet(() -> GitHubAppConfigSummary.notConfigured(
                        organizationId, EnvGitHubAppCredentialsProvider.isConfigured()));
    }

    /**
     * Creates or updates {@code organizationId}'s GitHub App config. {@code privateKeyPem}/{@code
     * webhookSecret} of {@code null} or blank mean "leave the currently stored value unchanged" —
     * see class javadoc. Throws {@link IllegalArgumentException} if {@code appId} is blank, or if
     * either secret field is blank on a genuinely new (first-time) config for this organization.
     */
    public GitHubAppConfigSummary upsert(
            UUID organizationId, String appId, String privateKeyPem, String webhookSecret, String actorPrincipal) {
        if (appId == null || appId.isBlank()) {
            throw new IllegalArgumentException("appId is required");
        }

        Optional<OrgGitHubAppConfigEntity> existing = repository.findByOrganizationId(organizationId);
        boolean isCreate = existing.isEmpty();
        Instant now = Instant.now();

        OrgGitHubAppConfigEntity entity = existing.orElseGet(() -> OrgGitHubAppConfigEntity.builder()
                .organizationId(organizationId)
                .createdAt(now)
                .build());

        entity.setAppId(appId);

        if (privateKeyPem != null && !privateKeyPem.isBlank()) {
            entity.setEncryptedPrivateKey(cipher.encryptToBase64(privateKeyPem));
        } else if (isCreate) {
            throw new IllegalArgumentException("privateKeyPem is required when configuring a GitHub App for the first time");
        }

        if (webhookSecret != null && !webhookSecret.isBlank()) {
            entity.setEncryptedWebhookSecret(cipher.encryptToBase64(webhookSecret));
        } else if (isCreate) {
            throw new IllegalArgumentException("webhookSecret is required when configuring a GitHub App for the first time");
        }

        entity.setUpdatedAt(now);
        GitHubAppConfigSummary after = toSummary(repository.save(entity));
        // Never audits the real key/secret — before/after are both already-masked summaries.
        GitHubAppConfigSummary before = existing.map(GitHubAppConfigService::toSummary).orElse(null);
        auditService.record(ActorType.USER, actorPrincipal, isCreate ? "CREATE" : "UPDATE", "GitHubAppConfig",
                after.id(), before == null ? null : objectMapper.valueToTree(before), objectMapper.valueToTree(after),
                null, null, organizationId, null, null);
        return after;
    }

    private static GitHubAppConfigSummary toSummary(OrgGitHubAppConfigEntity entity) {
        return new GitHubAppConfigSummary(
                entity.getId(),
                entity.getOrganizationId(),
                entity.getAppId(),
                entity.getEncryptedPrivateKey() != null && !entity.getEncryptedPrivateKey().isBlank(),
                entity.getEncryptedWebhookSecret() != null && !entity.getEncryptedWebhookSecret().isBlank(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                true,
                EnvGitHubAppCredentialsProvider.isConfigured());
    }
}
