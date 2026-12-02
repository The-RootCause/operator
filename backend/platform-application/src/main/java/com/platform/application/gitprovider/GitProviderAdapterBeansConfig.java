package com.platform.application.gitprovider;

import com.platform.application.config.GitLabProperties;
import com.platform.application.config.GiteaProperties;
import com.platform.gitlabsync.GitLabProviderAdapter;
import com.platform.giteasync.GiteaProviderAdapter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Bean wiring for the two non-GitHub {@code GitProviderPort} adapters
 * ({@link GitLabProviderAdapter}, {@link GiteaProviderAdapter}) — kept separate from
 * {@code github.GitHubSyncBeansConfig} (the GitHub adapter) and from {@link GitSyncBeansConfig}
 * (the provider-neutral {@code GitProviderRegistry}, built from every {@code GitProviderPort} bean
 * Spring finds, this class's two beans included).
 *
 * <p>Both adapters are plain, framework-free classes (no {@code @Component}/{@code @Service}) by
 * the same convention {@code platform-github-sync}'s classes follow — see
 * {@code backend/CLAUDE.md}'s "GitProviderPort" section.
 *
 * <p>Neither has a per-project credential store (see {@code V1__init.sql}'s comment on
 * {@code projects.git_provider}): a single global bot credential per provider
 * ({@link GitLabProperties} {@code gitlab.*}, {@link GiteaProperties} {@code gitea.*}) is enough
 * for this platform's self-hosted-instance model.
 * Local dev's {@code gitea.*} defaults point at {@code infra/docker-compose.yml}'s seeded Gitea
 * instance (host port 3001; the {@code backend} container itself uses the internal
 * {@code http://gitea:3000} hostname instead, set via that service's own environment block) so
 * {@code dev-run.sh}/{@code bootRun} can propose changes against a real git host with zero GitHub
 * App or GitLab account setup — see {@code infra/CLAUDE.md}'s "Gitea" section.
 */
@Configuration
public class GitProviderAdapterBeansConfig {

    @Bean
    public GitLabProviderAdapter gitLabProviderAdapter(GitLabProperties gitlab) {
        return new GitLabProviderAdapter(gitlab.baseUrl(), gitlab.token());
    }

    @Bean
    public GiteaProviderAdapter giteaProviderAdapter(GiteaProperties gitea) {
        return new GiteaProviderAdapter(gitea.baseUrl(), gitea.username(), gitea.password());
    }
}
