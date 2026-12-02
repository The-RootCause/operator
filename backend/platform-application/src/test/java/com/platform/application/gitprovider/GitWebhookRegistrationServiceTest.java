package com.platform.application.gitprovider;

import com.platform.application.config.GitWebhooksProperties;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderPort.WebhookRegistration;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GitWebhookRegistrationServiceTest {

    private ProjectRepository projectRepository;
    private GitProviderPort giteaPort;
    private AesGcmCipher cipher;
    private GitWebhookRegistrationService service;

    @BeforeEach
    void setUp() {
        projectRepository = mock(ProjectRepository.class);
        giteaPort = mock(GitProviderPort.class);
        when(giteaPort.provider()).thenReturn(GitProvider.GITEA);
        cipher = mock(AesGcmCipher.class);
        when(cipher.encryptToBase64(anyString())).thenAnswer(i -> "enc:" + i.getArgument(0));
        when(cipher.decryptFromBase64(anyString())).thenAnswer(i -> ((String) i.getArgument(0)).substring(4));
        service = new GitWebhookRegistrationService(projectRepository,
                new GitProviderRegistry(List.of(giteaPort)), cipher, new GitWebhooksProperties("http://backend:8080/", true));
    }

    private static ProjectEntity giteaProject(String encryptedSecret) {
        return ProjectEntity.builder().id(UUID.randomUUID()).organizationId(UUID.randomUUID())
                .name("P").slug("p").gitProvider(GitProvider.GITEA)
                .githubRepoOwner("platform-bot").githubRepoName("test-repo")
                .gitWebhookSecret(encryptedSecret).createdAt(Instant.now()).build();
    }

    @Test
    void firstConnectGeneratesAndStoresAnEncryptedSecretAndRegistersTheHook() {
        when(giteaPort.ensurePushWebhook(any(), any(), any())).thenReturn(WebhookRegistration.CREATED);
        ProjectEntity project = giteaProject(null);

        assertThat(service.ensureWebhook(project)).contains(WebhookRegistration.CREATED);

        ArgumentCaptor<String> secret = ArgumentCaptor.forClass(String.class);
        verify(giteaPort).ensurePushWebhook(eq(new GitRepoRef("platform-bot", "test-repo")),
                eq("http://backend:8080/webhooks/gitea"), secret.capture());
        assertThat(secret.getValue()).hasSize(64);
        assertThat(project.getGitWebhookSecret()).isEqualTo("enc:" + secret.getValue());
        verify(projectRepository).save(project);
    }

    @Test
    void reconnectReusesTheStoredSecret() {
        when(giteaPort.ensurePushWebhook(any(), any(), any())).thenReturn(WebhookRegistration.UPDATED);

        service.ensureWebhook(giteaProject("enc:existing-test-secret"));

        verify(giteaPort).ensurePushWebhook(any(), any(), eq("existing-test-secret"));
        verify(projectRepository, never()).save(any());
    }

    @Test
    void providerFailureIsSwallowed() {
        when(giteaPort.ensurePushWebhook(any(), any(), any())).thenThrow(new GitProviderException("down", null));

        assertThat(service.ensureWebhook(giteaProject(null))).isEmpty();
    }

    @Test
    void githubAndGitlessProjectsAreSkipped() {
        ProjectEntity github = giteaProject(null);
        github.setGitProvider(GitProvider.GITHUB);
        ProjectEntity gitless = giteaProject(null);
        gitless.setGithubRepoName(null);

        assertThat(service.ensureWebhook(github)).isEmpty();
        assertThat(service.ensureWebhook(gitless)).isEmpty();
        verify(giteaPort, never()).ensurePushWebhook(any(), any(), any());
    }
}
