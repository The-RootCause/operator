package com.platform.application.gitprovider;

import com.platform.sync.ConfigFileParser;
import com.platform.sync.ConflictNotificationPort;
import com.platform.sync.EnvironmentSyncListener;
import com.platform.sync.diff.SemanticDiffService;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.parsing.YamlConfigFileParser;
import com.platform.sync.serialize.YamlEntitySerializer;
import com.platform.sync.webhook.BranchSyncCoordinator;
import com.platform.sync.webhook.EnvironmentLookup;
import com.platform.sync.write.GitWriteService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Provider-neutral bean wiring for {@code platform-syncintegration}'s plain (stereotype-free)
 * classes: the {@link GitProviderRegistry} over every {@link GitProviderPort} bean, the write and
 * diff services on top of it, the YAML parser/serializer and the push-webhook
 * {@link BranchSyncCoordinator}. The adapters themselves come from
 * {@code github.GitHubSyncBeansConfig} (GitHub) and {@link GitProviderAdapterBeansConfig}
 * (GitLab, Gitea).
 */
@Configuration
public class GitSyncBeansConfig {

    @Bean
    public ConfigFileParser configFileParser() {
        return new YamlConfigFileParser();
    }

    @Bean
    public YamlEntitySerializer yamlEntitySerializer() {
        return new YamlEntitySerializer();
    }

    /**
     * Built from every {@link GitProviderPort} bean on the classpath: {@code gitHubProviderAdapter}
     * plus {@code gitLabProviderAdapter}/{@code giteaProviderAdapter} ({@code platform-gitlab-sync}/
     * {@code platform-gitea-sync} are on the runtime classpath via {@code platform-application}'s own
     * {@code build.gradle.kts}).
     */
    @Bean
    public GitProviderRegistry gitProviderRegistry(List<GitProviderPort> providerPorts) {
        return new GitProviderRegistry(providerPorts);
    }

    @Bean
    public GitWriteService gitWriteService(GitProviderRegistry gitProviderRegistry) {
        return new GitWriteService(gitProviderRegistry);
    }

    @Bean
    public SemanticDiffService semanticDiffService(
            GitProviderRegistry gitProviderRegistry, ConfigFileParser configFileParser,
            ConflictNotificationPort conflictNotificationPort) {
        return new SemanticDiffService(gitProviderRegistry, configFileParser, conflictNotificationPort);
    }

    /** Shared by GitHub, Gitea and GitLab push webhooks (see its class javadoc). */
    @Bean
    public BranchSyncCoordinator branchSyncCoordinator(
            EnvironmentLookup environmentLookup, EnvironmentSyncListener syncListener,
            GitProviderRegistry gitProviderRegistry) {
        return new BranchSyncCoordinator(environmentLookup, syncListener, gitProviderRegistry);
    }
}
