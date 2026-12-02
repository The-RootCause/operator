package com.platform.application.gitprovider;

import com.platform.application.config.GitHubProperties;
import com.platform.application.config.GitLabProperties;
import com.platform.application.config.GiteaProperties;
import com.platform.domain.GitProvider;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Step 8: the project API exposes the repository's web URL, self-hosted hosts included. */
class GitHostUrlsTest {

    private final GitHostUrls urls = new GitHostUrls(
            new GitHubProperties("https://github.com/", new GitHubProperties.Template("CHANGE_ME", "CHANGE_ME")),
            new GitLabProperties("https://gitlab.com", "CHANGE_ME", "https://gitlab.example.test", ""),
            new GiteaProperties("http://gitea:3000", "platform-bot", "CHANGE_ME", "http://localhost:23001/", ""));

    @Test
    void buildsRepoAndHostUrlsPerProvider() {
        assertThat(urls.repoUrl(GitProvider.GITHUB, "team", "agents")).isEqualTo("https://github.com/team/agents");
        assertThat(urls.repoUrl(GitProvider.GITLAB, "team", "agents")).isEqualTo("https://gitlab.example.test/team/agents");
        assertThat(urls.repoUrl(GitProvider.GITEA, "team", "agents")).isEqualTo("http://localhost:23001/team/agents");
        assertThat(urls.hostBaseUrl(GitProvider.GITEA)).isEqualTo("http://localhost:23001");
    }

    @Test
    void noRepositoryMeansNoUrl() {
        assertThat(urls.repoUrl(GitProvider.GITHUB, null, null)).isNull();
        assertThat(urls.repoUrl(null, "team", "agents")).isNull();
        assertThat(urls.hostBaseUrl(null)).isNull();
    }
}
