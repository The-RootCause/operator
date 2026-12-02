package com.platform.application.org;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.persistence.jpa.entity.OrgGitHubAppConfigEntity;
import com.platform.persistence.jpa.repository.OrgGitHubAppConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Locks in {@link GitHubAppConfigService}'s masking + "leave unchanged on null" update
 * semantics -- the same discipline {@code EnvironmentVariableService} established for
 * {@code environment_variables}, applied here to {@code org_github_app_configs}.
 */
class GitHubAppConfigServiceTest {

    private static final UUID ORG_ID = UUID.randomUUID();

    private OrgGitHubAppConfigRepository repository;
    private AesGcmCipher cipher;
    private AuditService auditService;
    private GitHubAppConfigService service;

    @BeforeEach
    void setUp() {
        repository = mock(OrgGitHubAppConfigRepository.class);
        cipher = mock(AesGcmCipher.class);
        auditService = mock(AuditService.class);
        service = new GitHubAppConfigService(repository, cipher, auditService, new ObjectMapper().findAndRegisterModules());

        when(cipher.encryptToBase64(any())).thenAnswer(invocation -> "enc(" + invocation.getArgument(0) + ")");
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void getNeverReturnsRealSecretFields() {
        OrgGitHubAppConfigEntity entity = OrgGitHubAppConfigEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(ORG_ID)
                .appId("123456")
                .encryptedPrivateKey("enc(real-pem)")
                .encryptedWebhookSecret("enc(real-secret)")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(repository.findByOrganizationId(ORG_ID)).thenReturn(Optional.of(entity));

        GitHubAppConfigSummary summary = service.get(ORG_ID);

        assertThat(summary.configured()).isTrue();
        assertThat(summary.appId()).isEqualTo("123456");
        assertThat(summary.hasPrivateKey()).isTrue();
        assertThat(summary.hasWebhookSecret()).isTrue();
        // Compile-time guarantee too: GitHubAppConfigSummary has no field capable of carrying
        // privateKeyPem/webhookSecret at all -- this assertion just documents the intent.
    }

    @Test
    void getReturnsANotConfiguredSummaryWhenOrgHasNoConfig() {
        when(repository.findByOrganizationId(ORG_ID)).thenReturn(Optional.empty());

        GitHubAppConfigSummary summary = service.get(ORG_ID);

        assertThat(summary.configured()).isFalse();
        assertThat(summary.organizationId()).isEqualTo(ORG_ID);
        assertThat(summary.id()).isNull();
        assertThat(summary.appId()).isNull();
        assertThat(summary.hasPrivateKey()).isFalse();
        assertThat(summary.hasWebhookSecret()).isFalse();
    }

    @Test
    void firstTimeUpsertRequiresBothSecretFields() {
        when(repository.findByOrganizationId(ORG_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.upsert(ORG_ID, "123456", null, "webhook-secret", "user-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("privateKeyPem");

        assertThatThrownBy(() -> service.upsert(ORG_ID, "123456", "pem", null, "user-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("webhookSecret");

        verify(repository, never()).save(any());
    }

    @Test
    void firstTimeUpsertRequiresAppId() {
        assertThatThrownBy(() -> service.upsert(ORG_ID, null, "pem", "secret", "user-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("appId");
        assertThatThrownBy(() -> service.upsert(ORG_ID, "  ", "pem", "secret", "user-1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void firstTimeUpsertSucceedsWithAllFieldsAndAudits() {
        when(repository.findByOrganizationId(ORG_ID)).thenReturn(Optional.empty());

        GitHubAppConfigSummary result = service.upsert(ORG_ID, "123456", "pem-contents", "webhook-secret", "user-1");

        assertThat(result.appId()).isEqualTo("123456");
        assertThat(result.hasPrivateKey()).isTrue();
        assertThat(result.hasWebhookSecret()).isTrue();
        verify(cipher).encryptToBase64("pem-contents");
        verify(cipher).encryptToBase64("webhook-secret");
        verify(auditService).record(any(), eq("user-1"), eq("CREATE"), eq("GitHubAppConfig"), any(),
                eq(null), any(), eq(null), eq(null), eq(ORG_ID), eq(null), eq(null));
    }

    @Test
    void updateWithNullSecretFieldsLeavesStoredValuesUnchanged() {
        OrgGitHubAppConfigEntity existing = OrgGitHubAppConfigEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(ORG_ID)
                .appId("123456")
                .encryptedPrivateKey("enc(existing-pem)")
                .encryptedWebhookSecret("enc(existing-secret)")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(repository.findByOrganizationId(ORG_ID)).thenReturn(Optional.of(existing));

        GitHubAppConfigSummary result = service.upsert(ORG_ID, "999999", null, null, "user-1");

        assertThat(result.appId()).isEqualTo("999999");
        assertThat(result.hasPrivateKey()).isTrue();
        assertThat(result.hasWebhookSecret()).isTrue();
        assertThat(existing.getEncryptedPrivateKey()).isEqualTo("enc(existing-pem)"); // untouched
        assertThat(existing.getEncryptedWebhookSecret()).isEqualTo("enc(existing-secret)"); // untouched
        verify(cipher, never()).encryptToBase64(any());
        verify(auditService).record(any(), eq("user-1"), eq("UPDATE"), eq("GitHubAppConfig"), any(),
                any(), any(), eq(null), eq(null), eq(ORG_ID), eq(null), eq(null));
    }

    @Test
    void updateWithBlankSecretFieldsAlsoLeavesStoredValuesUnchanged() {
        OrgGitHubAppConfigEntity existing = OrgGitHubAppConfigEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(ORG_ID)
                .appId("123456")
                .encryptedPrivateKey("enc(existing-pem)")
                .encryptedWebhookSecret("enc(existing-secret)")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(repository.findByOrganizationId(ORG_ID)).thenReturn(Optional.of(existing));

        service.upsert(ORG_ID, "123456", "   ", "", "user-1");

        assertThat(existing.getEncryptedPrivateKey()).isEqualTo("enc(existing-pem)");
        assertThat(existing.getEncryptedWebhookSecret()).isEqualTo("enc(existing-secret)");
    }

    @Test
    void updateWithNewSecretValuesReplacesThem() {
        OrgGitHubAppConfigEntity existing = OrgGitHubAppConfigEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(ORG_ID)
                .appId("123456")
                .encryptedPrivateKey("enc(existing-pem)")
                .encryptedWebhookSecret("enc(existing-secret)")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        when(repository.findByOrganizationId(ORG_ID)).thenReturn(Optional.of(existing));

        service.upsert(ORG_ID, "123456", "new-pem", "new-secret", "user-1");

        assertThat(existing.getEncryptedPrivateKey()).isEqualTo("enc(new-pem)");
        assertThat(existing.getEncryptedWebhookSecret()).isEqualTo("enc(new-secret)");
    }
}
