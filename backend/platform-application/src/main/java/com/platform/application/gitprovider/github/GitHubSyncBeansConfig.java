package com.platform.application.gitprovider.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.config.GitHubProperties;
import com.platform.githubsync.app.GitHubAppAuthenticator;
import com.platform.githubsync.app.GitHubAppCredentialsProvider;
import com.platform.githubsync.app.GitHubClientFactory;
import com.platform.githubsync.app.GitHubInstallationResolver;
import com.platform.githubsync.app.InstallationTokenProvider;
import com.platform.githubsync.client.GitHubDataApiClient;
import com.platform.githubsync.merge.EnvironmentMergeService;
import com.platform.githubsync.provisioning.ProjectRepositoryProvisioner;
import com.platform.githubsync.webhook.PullRequestEvent;
import com.platform.githubsync.webhook.PullRequestEventHandler;
import com.platform.githubsync.webhook.PullRequestReviewEvent;
import com.platform.githubsync.webhook.PullRequestReviewEventHandler;
import com.platform.githubsync.webhook.PushEventHandler;
import com.platform.githubsync.webhook.WebhookSignatureVerifier;
import com.platform.githubsync.write.GitHubProviderAdapter;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.webhook.BranchSyncCoordinator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;


/**
 * Manual bean wiring for {@code platform-github-sync}'s classes. Every class in that module
 * except {@code GitHubWebhookController} (already a bare {@code @RestController}) is a plain,
 * constructor-injected class with no Spring stereotype annotation — by design, per that module's
 * own doc comment ("depends only on platform-syncintegration + platform-domain ... so it can be
 * built/tested standalone"). Since {@code GitHubWebhookController} itself needs several of these
 * as constructor dependencies (and the merge/write endpoints {@code platform-api} will call need
 * the rest), this module — the one place that already depends on both {@code platform-github-sync}
 * and {@code platform-persistence} — is where they're turned into beans. GitHub-only beans live
 * here; the provider-neutral ones ({@code GitProviderRegistry}, {@code GitWriteService}, the YAML
 * parser/serializer, {@code SemanticDiffService}, {@code BranchSyncCoordinator}) are in
 * {@link com.platform.application.gitprovider.GitSyncBeansConfig}.
 */
@Configuration
public class GitHubSyncBeansConfig {

    private static final Logger log = LoggerFactory.getLogger(GitHubSyncBeansConfig.class);

    // GitHubAppCredentialsProvider is no longer declared as a @Bean here — the real, org-aware
    // implementation (OrgAwareGitHubAppCredentialsProvider, in this same package) is a plain
    // @Service, auto-detected by component scanning like GitHubInstallationResolverImpl below,
    // since (like that class) it needs a persistence-backed repository this manually-wired
    // module doesn't otherwise construct.

    @Bean
    public GitHubAppAuthenticator gitHubAppAuthenticator(GitHubAppCredentialsProvider credentialsProvider) {
        return new GitHubAppAuthenticator(credentialsProvider);
    }

    @Bean
    public InstallationTokenProvider installationTokenProvider(GitHubAppAuthenticator authenticator) {
        return new InstallationTokenProvider(authenticator);
    }

    @Bean
    public GitHubClientFactory gitHubClientFactory(
            InstallationTokenProvider tokenProvider, GitHubInstallationResolver installationResolver) {
        return new GitHubClientFactory(tokenProvider, installationResolver);
    }

    @Bean
    public GitHubDataApiClient gitHubDataApiClient(GitHubClientFactory clientFactory) {
        return new GitHubDataApiClient(clientFactory);
    }

    @Bean
    public GitHubProviderAdapter gitHubProviderAdapter(GitHubDataApiClient dataApiClient) {
        return new GitHubProviderAdapter(dataApiClient);
    }

    /**
     * Takes both {@link GitProviderRegistry} (the provider-neutral preview/pull-request path) and
     * {@link GitHubDataApiClient} (the GitHub-only atomic no-pull-request merge path, which has no
     * Gitea/GitLab equivalent — see {@link EnvironmentMergeService}'s class javadoc).
     */
    @Bean
    public EnvironmentMergeService environmentMergeService(
            GitProviderRegistry gitProviderRegistry, GitHubDataApiClient dataApiClient) {
        return new EnvironmentMergeService(gitProviderRegistry, dataApiClient);
    }

    @Bean
    public WebhookSignatureVerifier webhookSignatureVerifier() {
        return new WebhookSignatureVerifier();
    }

    @Bean
    public PushEventHandler pushEventHandler(ObjectMapper objectMapper, BranchSyncCoordinator branchSyncCoordinator) {
        return new PushEventHandler(objectMapper, branchSyncCoordinator);
    }

    /**
     * Phase 1 doesn't automatically drive the merge/semantic-diff engine off {@code pull_request}
     * events (per that handler's own javadoc — "a documented follow-up"); this sink just logs the
     * parsed event so the webhook endpoint still acknowledges deliveries correctly.
     */
    @Bean
    public PullRequestEventHandler pullRequestEventHandler(ObjectMapper objectMapper) {
        return new PullRequestEventHandler(objectMapper, GitHubSyncBeansConfig::logPullRequestEvent);
    }

    @Bean
    public PullRequestReviewEventHandler pullRequestReviewEventHandler(ObjectMapper objectMapper) {
        return new PullRequestReviewEventHandler(objectMapper, GitHubSyncBeansConfig::logPullRequestReviewEvent);
    }

    /**
     * {@code github.template.owner}/{@code github.template.repo} ({@link GitHubProperties.Template})
     * identify this platform's project-scaffold template repo (the "generate from template" source)
     * — not present in {@code infra/docker-compose.yml} yet; the {@code CHANGE_ME} defaults keep this
     * bean constructible, but they need real values before project provisioning actually works end
     * to end.
     */
    @Bean
    public ProjectRepositoryProvisioner projectRepositoryProvisioner(
            InstallationTokenProvider tokenProvider, GitHubProperties gitHubProperties) {
        GitHubProperties.Template template = gitHubProperties.template();
        return new ProjectRepositoryProvisioner(tokenProvider, template.owner(), template.repo());
    }

    private static void logPullRequestEvent(PullRequestEvent event) {
        log.info("Received pull_request event: {}#{} action={} merged={}",
                event.repoOwner() + "/" + event.repoName(), event.number(), event.action(), event.merged());
    }

    private static void logPullRequestReviewEvent(PullRequestReviewEvent event) {
        log.info("Received pull_request_review event: {}#{} action={} state={}",
                event.repoOwner() + "/" + event.repoName(), event.prNumber(), event.action(), event.reviewState());
    }
}
