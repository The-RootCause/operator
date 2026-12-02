package com.platform.application.gitprovider;

import com.platform.application.config.GitLabProperties;
import com.platform.application.config.GiteaProperties;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.webhook.GitWebhookSecretResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Implements {@link GitWebhookSecretResolver}: candidate secrets for an inbound Gitea/GitLab push
 * are (1) the decrypted {@code projects.git_webhook_secret} of every project connected to the
 * named repo on that provider (auto-registered hooks), then (2) the provider's optional
 * platform-wide secret, {@code gitea.webhook-secret} / {@code gitlab.webhook-secret} (for hooks an
 * operator configured by hand; blank = none).
 */
@Service
public class GitWebhookSecretResolverImpl implements GitWebhookSecretResolver {

    private static final Logger log = LoggerFactory.getLogger(GitWebhookSecretResolverImpl.class);

    private final ProjectRepository projectRepository;
    private final AesGcmCipher cipher;
    private final String giteaPlatformSecret;
    private final String gitLabPlatformSecret;

    public GitWebhookSecretResolverImpl(ProjectRepository projectRepository, AesGcmCipher cipher,
                                        GiteaProperties gitea, GitLabProperties gitLab) {
        this.projectRepository = projectRepository;
        this.cipher = cipher;
        this.giteaPlatformSecret = gitea.webhookSecret();
        this.gitLabPlatformSecret = gitLab.webhookSecret();
    }

    @Override
    public List<String> candidateSecrets(GitProvider provider, String repoOwner, String repoName) {
        List<String> candidates = new ArrayList<>();
        if (repoOwner != null && repoName != null) {
            for (ProjectEntity project : projectRepository.findByRepoOnProvider(provider, repoOwner, repoName)) {
                if (project.getGitWebhookSecret() == null) {
                    continue;
                }
                try {
                    candidates.add(cipher.decryptFromBase64(project.getGitWebhookSecret()));
                } catch (RuntimeException e) {
                    log.warn("Could not decrypt the webhook secret of project {}: {}", project.getId(), e.getMessage());
                }
            }
        }
        String platformSecret = switch (provider) {
            case GITEA -> giteaPlatformSecret;
            case GITLAB -> gitLabPlatformSecret;
            default -> null;
        };
        if (platformSecret != null && !platformSecret.isBlank()) {
            candidates.add(platformSecret);
        }
        return candidates;
    }
}
