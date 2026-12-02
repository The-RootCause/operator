package com.platform.application.gitprovider;

import com.platform.application.config.GitWebhooksProperties;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderPort.WebhookRegistration;
import com.platform.sync.git.GitRepoRef;
import com.platform.sync.git.GitProviderRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Startup pass over existing projects + the on-demand re-register used by the endpoint. */
class GitWebhookStartupRegistrarTest {

    private ProjectRepository projectRepository;
    private GitProviderPort giteaPort;
    private GitProviderPort gitLabPort;
    private GitWebhookRegistrationService service;

    @BeforeEach
    void setUp() {
        projectRepository = mock(ProjectRepository.class);
        giteaPort = mock(GitProviderPort.class);
        when(giteaPort.provider()).thenReturn(GitProvider.GITEA);
        gitLabPort = mock(GitProviderPort.class);
        when(gitLabPort.provider()).thenReturn(GitProvider.GITLAB);
        AesGcmCipher cipher = mock(AesGcmCipher.class);
        when(cipher.encryptToBase64(anyString())).thenAnswer(i -> "enc:" + i.getArgument(0));
        when(cipher.decryptFromBase64(anyString())).thenAnswer(i -> ((String) i.getArgument(0)).substring(4));
        service = new GitWebhookRegistrationService(projectRepository,
                new GitProviderRegistry(List.of(giteaPort, gitLabPort)), cipher, new GitWebhooksProperties("http://backend:8080", true));
    }

    private static ProjectEntity project(GitProvider provider, String repoName, String encryptedSecret) {
        return ProjectEntity.builder().id(UUID.randomUUID()).organizationId(UUID.randomUUID())
                .name("P").slug("p-" + UUID.randomUUID()).gitProvider(provider)
                .githubRepoOwner(repoName == null ? null : "example-org").githubRepoName(repoName)
                .gitWebhookSecret(encryptedSecret).createdAt(Instant.now()).build();
    }

    @Test
    void startupEnsuresGiteaAndGitLabProjectsAndSkipsGitHubAndGitless() {
        ProjectEntity gitea = project(GitProvider.GITEA, "agents", "enc:stored-test-secret");
        ProjectEntity gitLab = project(GitProvider.GITLAB, "agents", "enc:stored-test-secret");
        ProjectEntity github = project(GitProvider.GITHUB, "agents", null);
        ProjectEntity gitless = project(GitProvider.GITEA, null, null);
        when(projectRepository.findAll()).thenReturn(List.of(gitea, gitLab, github, gitless));
        when(giteaPort.ensurePushWebhook(any(), any(), any())).thenReturn(WebhookRegistration.UPDATED);
        when(gitLabPort.ensurePushWebhook(any(), any(), any())).thenReturn(WebhookRegistration.CREATED);

        int attempted = new GitWebhookStartupRegistrar(projectRepository, service, new GitWebhooksProperties("http://backend:8080", true)).registerAll();

        assertThat(attempted).isEqualTo(2);
        verify(giteaPort).ensurePushWebhook(new GitRepoRef("example-org", "agents"),
                "http://backend:8080/webhooks/gitea", "stored-test-secret");
        verify(gitLabPort).ensurePushWebhook(new GitRepoRef("example-org", "agents"),
                "http://backend:8080/webhooks/gitlab", "stored-test-secret");
        verify(giteaPort, times(1)).ensurePushWebhook(any(), any(), any());
    }

    @Test
    void startupGeneratesAndStoresAMissingSecret() {
        ProjectEntity gitea = project(GitProvider.GITEA, "agents", null);
        when(projectRepository.findAll()).thenReturn(List.of(gitea));
        when(giteaPort.ensurePushWebhook(any(), any(), any())).thenReturn(WebhookRegistration.CREATED);

        new GitWebhookStartupRegistrar(projectRepository, service, new GitWebhooksProperties("http://backend:8080", true)).registerAll();

        assertThat(gitea.getGitWebhookSecret()).startsWith("enc:").hasSize(4 + 64);
        verify(projectRepository).save(gitea);
        verify(giteaPort).ensurePushWebhook(any(), any(), eq(gitea.getGitWebhookSecret().substring(4)));
    }

    @Test
    void oneFailingProjectDoesNotStopTheOthers() {
        ProjectEntity broken = project(GitProvider.GITEA, "broken", "enc:a-test-secret");
        ProjectEntity fine = project(GitProvider.GITLAB, "fine", "enc:a-test-secret");
        when(projectRepository.findAll()).thenReturn(List.of(broken, fine));
        when(giteaPort.ensurePushWebhook(any(), any(), any())).thenThrow(new GitProviderException("down", null));
        when(gitLabPort.ensurePushWebhook(any(), any(), any())).thenReturn(WebhookRegistration.UPDATED);

        assertThat(new GitWebhookStartupRegistrar(projectRepository, service, new GitWebhooksProperties("http://backend:8080", true)).registerAll()).isEqualTo(2);
        verify(gitLabPort).ensurePushWebhook(any(), any(), any());
    }

    @Test
    void listingFailureIsNonFatal() {
        when(projectRepository.findAll()).thenThrow(new IllegalStateException("db down"));

        assertThat(new GitWebhookStartupRegistrar(projectRepository, service, new GitWebhooksProperties("http://backend:8080", true)).registerAll()).isZero();
    }

    @Test
    void disabledOrBlankCallbackSkipsTheStartupPass() {
        new GitWebhookStartupRegistrar(projectRepository, service, new GitWebhooksProperties("http://backend:8080", false)).onApplicationReady();
        GitWebhookRegistrationService blank = new GitWebhookRegistrationService(projectRepository,
                new GitProviderRegistry(List.of(giteaPort)), mock(AesGcmCipher.class), new GitWebhooksProperties(" ", true));
        new GitWebhookStartupRegistrar(projectRepository, blank, new GitWebhooksProperties(" ", true)).onApplicationReady();

        verifyNoInteractions(projectRepository);
    }

    // ---- reregister (POST /api/v1/projects/{projectId}/git-webhook) ----

    @Test
    void reregisterReturnsTheOutcomeAndUrl() {
        ProjectEntity gitea = project(GitProvider.GITEA, "agents", "enc:a-test-secret");
        when(projectRepository.findById(gitea.getId())).thenReturn(Optional.of(gitea));
        when(giteaPort.ensurePushWebhook(any(), any(), any())).thenReturn(WebhookRegistration.CREATED);

        GitWebhookRegistrationResult result = service.reregister(gitea.getId());

        assertThat(result.registered()).isTrue();
        assertThat(result.url()).isEqualTo("http://backend:8080/webhooks/gitea");
        assertThat(result.message()).isNotBlank();
    }

    @Test
    void reregisterReportsProviderFailureInTheBody() {
        ProjectEntity gitea = project(GitProvider.GITEA, "agents", "enc:a-test-secret");
        when(projectRepository.findById(gitea.getId())).thenReturn(Optional.of(gitea));
        when(giteaPort.ensurePushWebhook(any(), any(), any())).thenThrow(new GitProviderException("forbidden", null));

        GitWebhookRegistrationResult result = service.reregister(gitea.getId());

        assertThat(result.registered()).isFalse();
        assertThat(result.message()).contains("forbidden");
    }

    @Test
    void reregisterRejectsGitHubAndGitlessProjectsAndUnknownIds() {
        ProjectEntity github = project(GitProvider.GITHUB, "agents", null);
        ProjectEntity gitless = project(GitProvider.GITEA, null, null);
        when(projectRepository.findById(github.getId())).thenReturn(Optional.of(github));
        when(projectRepository.findById(gitless.getId())).thenReturn(Optional.of(gitless));

        assertThatThrownBy(() -> service.reregister(github.getId())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reregister(gitless.getId())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reregister(UUID.randomUUID())).isInstanceOf(NoSuchElementException.class);
        verify(giteaPort, never()).ensurePushWebhook(any(), any(), any());
    }
}
