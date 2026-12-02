package com.platform.application.gitprovider;

import com.platform.application.config.GitWebhooksProperties;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.git.GitProviderPort.WebhookRegistration;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * Auto-registers the inbound push webhook ({@code POST /webhooks/gitea|gitlab}) on a Gitea/GitLab
 * project's repo when the project is connected (created with a repo). Best-effort: any failure is
 * logged and swallowed, so connecting never fails because of it. Idempotent: the project keeps one
 * secret (generated once, stored AES-GCM encrypted in {@code projects.git_webhook_secret}) and the
 * adapter updates an existing hook with the same callback URL instead of adding a second one.
 *
 * <p>The callback base is {@code platform.git-webhooks.callback-base-url}
 * ({@code PLATFORM_GIT_WEBHOOK_BASE_URL}): the backend's origin as the git host can reach it (in
 * the bundled compose, Gitea reaches the backend container at {@code http://backend:8080}). Blank
 * disables auto-registration.
 */
@Service
public class GitWebhookRegistrationService {

    private static final Logger log = LoggerFactory.getLogger(GitWebhookRegistrationService.class);

    private final ProjectRepository projectRepository;
    private final GitProviderRegistry gitProviderRegistry;
    private final AesGcmCipher cipher;
    private final String callbackBaseUrl;
    private final SecureRandom secureRandom = new SecureRandom();

    public GitWebhookRegistrationService(ProjectRepository projectRepository, GitProviderRegistry gitProviderRegistry,
                                         AesGcmCipher cipher,
                                         GitWebhooksProperties properties) {
        this.projectRepository = projectRepository;
        this.gitProviderRegistry = gitProviderRegistry;
        this.cipher = cipher;
        String callbackBaseUrl = properties.callbackBaseUrl();
        this.callbackBaseUrl = callbackBaseUrl == null ? "" : callbackBaseUrl.trim().replaceAll("/+$", "");
    }

    /** The hook URL for {@code provider}, e.g. {@code http://backend:8080/webhooks/gitea}. */
    public Optional<String> callbackUrl(GitProvider provider) {
        if (callbackBaseUrl.isEmpty() || (provider != GitProvider.GITEA && provider != GitProvider.GITLAB)) {
            return Optional.empty();
        }
        return Optional.of(callbackBaseUrl + "/webhooks/" + provider.name().toLowerCase());
    }

    /** Never throws. Returns what happened, or empty when skipped/failed (logged). */
    public Optional<WebhookRegistration> ensureWebhook(ProjectEntity project) {
        return Optional.ofNullable(attempt(project).registration());
    }

    /**
     * Re-registers the push webhook of one project on demand ({@code POST
     * /api/v1/projects/{projectId}/git-webhook}). Provider failures don't throw: they come back as
     * {@code registered=false} with a message.
     *
     * @throws NoSuchElementException unknown project
     * @throws IllegalArgumentException a GitHub (the GitHub App owns its webhook) or gitless project
     */
    public GitWebhookRegistrationResult reregister(UUID projectId) {
        ProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + projectId));
        if (!supportsHookRegistration(project)) {
            throw new IllegalArgumentException(isBlank(project.getGithubRepoOwner()) || isBlank(project.getGithubRepoName())
                    ? "This project has no git repository, so it has no push webhook."
                    : "Push webhooks are registered only for Gitea and GitLab projects "
                    + "(a GitHub project's webhook belongs to the GitHub App).");
        }
        Attempt attempt = attempt(project);
        String url = callbackUrl(project.getGitProvider()).orElse(null);
        if (attempt.registration() == null) {
            return new GitWebhookRegistrationResult(false, url, attempt.message());
        }
        return new GitWebhookRegistrationResult(attempt.registration() != WebhookRegistration.UNSUPPORTED, url,
                switch (attempt.registration()) {
                    case CREATED -> "Push webhook created.";
                    case UPDATED -> "Push webhook already existed; its secret and events were refreshed.";
                    case UNSUPPORTED -> "This provider does not support API-driven webhook registration.";
                });
    }

    /** True for a Gitea/GitLab project that has a repo (the only ones that get a hook). */
    public static boolean supportsHookRegistration(ProjectEntity project) {
        return (project.getGitProvider() == GitProvider.GITEA || project.getGitProvider() == GitProvider.GITLAB)
                && !isBlank(project.getGithubRepoOwner()) && !isBlank(project.getGithubRepoName());
    }

    /** Whether a callback base URL is configured at all (blank disables registration). */
    public boolean isEnabled() {
        return !callbackBaseUrl.isEmpty();
    }

    private record Attempt(WebhookRegistration registration, String message) {
    }

    private Attempt attempt(ProjectEntity project) {
        try {
            GitProvider provider = project.getGitProvider();
            if (isBlank(project.getGithubRepoOwner()) || isBlank(project.getGithubRepoName())) {
                return new Attempt(null, "The project has no git repository.");
            }
            Optional<String> url = callbackUrl(provider);
            if (url.isEmpty()) {
                return new Attempt(null, isEnabled()
                        ? "No push webhook is registered for this provider."
                        : "Webhook registration is disabled: PLATFORM_GIT_WEBHOOK_BASE_URL is blank.");
            }
            String secret;
            if (project.getGitWebhookSecret() == null) {
                byte[] raw = new byte[32];
                secureRandom.nextBytes(raw);
                secret = HexFormat.of().formatHex(raw);
                project.setGitWebhookSecret(cipher.encryptToBase64(secret));
                projectRepository.save(project);
            } else {
                secret = cipher.decryptFromBase64(project.getGitWebhookSecret());
            }
            WebhookRegistration result = gitProviderRegistry.forProvider(provider).ensurePushWebhook(
                    new GitRepoRef(project.getGithubRepoOwner(), project.getGithubRepoName()), url.get(), secret);
            log.info("Push webhook for project {} ({} {}/{}): {}", project.getId(), provider,
                    project.getGithubRepoOwner(), project.getGithubRepoName(), result);
            return new Attempt(result, null);
        } catch (RuntimeException e) {
            log.warn("Could not register the push webhook for project {} — pushes made outside the app won't "
                    + "auto-resync until a hook exists (an environment resync still works). Cause: {}",
                    project.getId(), e.getMessage());
            return new Attempt(null, "Could not register the webhook: " + e.getMessage());
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
