package com.platform.githubsync.app;

import com.platform.githubsync.GitHubSyncException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The GitHub App is optional: with no env configuration, loading fails clearly instead of crashing. */
class EnvGitHubAppCredentialsProviderTest {

    @Test
    void reportsNotConfiguredWhenNoAppIsSetUp() {
        assumeTrue(System.getenv("GITHUB_APP_ID") == null, "a real GitHub App is configured in this JVM");

        assertThat(EnvGitHubAppCredentialsProvider.isConfigured()).isFalse();
        assertThatThrownBy(() -> new EnvGitHubAppCredentialsProvider().load(null))
                .isInstanceOf(GitHubSyncException.class)
                .hasMessageContaining("No platform-wide GitHub App is configured");
    }
}
