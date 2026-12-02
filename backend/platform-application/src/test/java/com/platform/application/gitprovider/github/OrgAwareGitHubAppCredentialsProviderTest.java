package com.platform.application.gitprovider.github;

import com.platform.application.crypto.AesGcmCipher;
import com.platform.githubsync.app.GitHubAppCredentials;
import com.platform.githubsync.app.GitHubAppCredentialsProvider;
import com.platform.persistence.jpa.entity.OrgGitHubAppConfigEntity;
import com.platform.persistence.jpa.repository.OrgGitHubAppConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Locks in {@link OrgAwareGitHubAppCredentialsProvider}'s fallback policy: an org with a
 * configured {@code org_github_app_configs} row gets its own decrypted credentials (proving the
 * decrypt call actually happens, not just that a row exists); an org with none, or a {@code null}
 * organizationId (no org context at the call site), falls back to the platform-wide App --
 * additive, never a breaking cutover for pre-existing single-App deployments.
 *
 * <p>Every collaborator is mocked/faked (repository, cipher, and the platform-default fallback
 * provider itself, injected via the package-private testing constructor) so this test is fully
 * deterministic and has zero dependency on real {@code GITHUB_APP_ID}-style env vars or a real
 * {@code API_KEY_ENCRYPTION_SECRET} being set in the test JVM -- matching this repo's own
 * documented "mock every collaborator" convention for this kind of service test (see
 * {@code EnvironmentServiceTest}'s javadoc).
 */
class OrgAwareGitHubAppCredentialsProviderTest {

    private static final UUID CONFIGURED_ORG_ID = UUID.randomUUID();
    private static final UUID UNCONFIGURED_ORG_ID = UUID.randomUUID();
    private static final GitHubAppCredentials PLATFORM_DEFAULT_CREDENTIALS =
            new GitHubAppCredentials("platform-app-id", "platform-pem", "platform-webhook-secret");

    private OrgGitHubAppConfigRepository repository;
    private AesGcmCipher cipher;
    private GitHubAppCredentialsProvider platformDefault;
    private OrgAwareGitHubAppCredentialsProvider provider;

    @BeforeEach
    void setUp() {
        repository = mock(OrgGitHubAppConfigRepository.class);
        cipher = mock(AesGcmCipher.class);
        platformDefault = mock(GitHubAppCredentialsProvider.class);
        when(platformDefault.load(org.mockito.ArgumentMatchers.any()))
                .thenReturn(PLATFORM_DEFAULT_CREDENTIALS);
        provider = new OrgAwareGitHubAppCredentialsProvider(repository, cipher, platformDefault);

        OrgGitHubAppConfigEntity configured = OrgGitHubAppConfigEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(CONFIGURED_ORG_ID)
                .appId("123456")
                .encryptedPrivateKey("encrypted-pem-base64")
                .encryptedWebhookSecret("encrypted-webhook-secret-base64")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(repository.findByOrganizationId(CONFIGURED_ORG_ID)).thenReturn(Optional.of(configured));
        when(repository.findByOrganizationId(UNCONFIGURED_ORG_ID)).thenReturn(Optional.empty());
        when(cipher.decryptFromBase64("encrypted-pem-base64")).thenReturn("fake-test-pem-not-a-real-key");
        when(cipher.decryptFromBase64("encrypted-webhook-secret-base64")).thenReturn("org-webhook-secret");
    }

    @Test
    void returnsOrgsOwnDecryptedCredentialsWhenConfigured() {
        GitHubAppCredentials credentials = provider.load(CONFIGURED_ORG_ID);

        assertThat(credentials.appId()).isEqualTo("123456");
        assertThat(credentials.privateKeyPem()).isEqualTo("fake-test-pem-not-a-real-key");
        assertThat(credentials.webhookSecret()).isEqualTo("org-webhook-secret");
        verify(platformDefault, never()).load(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void fallsBackToPlatformDefaultWhenOrgHasNoConfig() {
        GitHubAppCredentials credentials = provider.load(UNCONFIGURED_ORG_ID);

        assertThat(credentials).isEqualTo(PLATFORM_DEFAULT_CREDENTIALS);
    }

    @Test
    void fallsBackToPlatformDefaultWhenOrganizationIdIsNull() {
        GitHubAppCredentials credentials = provider.load(null);

        assertThat(credentials).isEqualTo(PLATFORM_DEFAULT_CREDENTIALS);
        verify(repository, never()).findByOrganizationId(org.mockito.ArgumentMatchers.any());
    }
}
