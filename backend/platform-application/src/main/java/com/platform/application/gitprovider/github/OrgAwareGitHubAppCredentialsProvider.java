package com.platform.application.gitprovider.github;

import com.platform.application.crypto.AesGcmCipher;
import com.platform.githubsync.app.EnvGitHubAppCredentialsProvider;
import com.platform.githubsync.app.GitHubAppCredentials;
import com.platform.githubsync.app.GitHubAppCredentialsProvider;
import com.platform.persistence.jpa.entity.OrgGitHubAppConfigEntity;
import com.platform.persistence.jpa.repository.OrgGitHubAppConfigRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * The real, org-aware {@link GitHubAppCredentialsProvider}: tries the organization's own
 * DB-backed GitHub App config first ({@code org_github_app_configs}, via {@code
 * GitHubAppConfigService}'s underlying repository), falling back to the platform-wide
 * env-var-configured App ({@link EnvGitHubAppCredentialsProvider}) when the organization has none
 * configured — or when no organization context is available at all ({@code organizationId ==
 * null}).
 *
 * <p>This is the single {@link GitHubAppCredentialsProvider} bean in the running application
 * (auto-detected via {@code @Service}, replacing the plain {@code
 * new EnvGitHubAppCredentialsProvider()} bean {@code GitHubSyncBeansConfig} used to declare
 * directly) — additive, not a breaking cutover: every org that hasn't configured its own App still
 * gets exactly the same platform-wide App it always did.
 */
@Service
public class OrgAwareGitHubAppCredentialsProvider implements GitHubAppCredentialsProvider {

    private final OrgGitHubAppConfigRepository repository;
    private final AesGcmCipher cipher;
    private final GitHubAppCredentialsProvider platformDefault;

    @Autowired
    public OrgAwareGitHubAppCredentialsProvider(OrgGitHubAppConfigRepository repository, AesGcmCipher cipher) {
        this(repository, cipher, new EnvGitHubAppCredentialsProvider());
    }

    /** Visible for testing: lets a test substitute a fake platform-default provider instead of
     * depending on real {@code GITHUB_APP_ID}/etc. env vars being set in the test JVM (which
     * {@link EnvGitHubAppCredentialsProvider} reads directly via {@code System.getenv} and which
     * the JDK offers no portable way to fake in-process). Package-private and unannotated so
     * Spring never considers it — the {@code @Autowired} two-arg constructor above is always the
     * one used at runtime; if Spring ever did pick this one instead, it would need a bean of this
     * exact interface to inject as the third argument, i.e. itself — a circular dependency. */
    OrgAwareGitHubAppCredentialsProvider(
            OrgGitHubAppConfigRepository repository, AesGcmCipher cipher, GitHubAppCredentialsProvider platformDefault) {
        this.repository = repository;
        this.cipher = cipher;
        this.platformDefault = platformDefault;
    }

    @Override
    public GitHubAppCredentials load(UUID organizationId) {
        if (organizationId != null) {
            Optional<OrgGitHubAppConfigEntity> configured = repository.findByOrganizationId(organizationId);
            if (configured.isPresent()) {
                OrgGitHubAppConfigEntity entity = configured.get();
                return new GitHubAppCredentials(
                        entity.getAppId(),
                        cipher.decryptFromBase64(entity.getEncryptedPrivateKey()),
                        cipher.decryptFromBase64(entity.getEncryptedWebhookSecret()));
            }
        }
        return platformDefault.load(organizationId);
    }
}
