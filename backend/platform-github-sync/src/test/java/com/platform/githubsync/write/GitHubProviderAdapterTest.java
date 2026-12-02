package com.platform.githubsync.write;

import com.platform.domain.GitProvider;
import com.platform.githubsync.client.GitHubDataApiClient;
import com.platform.sync.git.GitProviderPort.GitCompareResult;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHCommit;
import org.kohsuke.github.GHCompare;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link GitHubProviderAdapter#compareRefs} is a trivial 1:1 mapping onto {@link
 * GitHubDataApiClient#compare} — this test locks in that mapping (ahead_by/behind_by/
 * files[].filename straight off GitHub's real Compare API response shape), same convention as
 * every other adapter method's "pure passthrough" behavior.
 */
class GitHubProviderAdapterTest {

    private static final GitRepoRef REPO = new GitRepoRef("acme", "widgets");

    @Test
    void providerIsGithub() {
        GitHubProviderAdapter adapter = new GitHubProviderAdapter(mock(GitHubDataApiClient.class));
        assertThat(adapter.provider()).isEqualTo(GitProvider.GITHUB);
    }

    @Test
    void compareRefs_mapsAheadByBehindByAndFileNamesDirectlyFromGHCompare() {
        GitHubDataApiClient dataApiClient = mock(GitHubDataApiClient.class);
        GHCompare compare = mock(GHCompare.class);
        when(compare.getAheadBy()).thenReturn(3);
        when(compare.getBehindBy()).thenReturn(1);

        GHCommit.File file1 = mock(GHCommit.File.class);
        when(file1.getFileName()).thenReturn("agents/oracle/agent.yaml");
        GHCommit.File file2 = mock(GHCommit.File.class);
        when(file2.getFileName()).thenReturn("tools/search/tool.yaml");
        when(compare.getFiles()).thenReturn(new GHCommit.File[] {file1, file2});

        when(dataApiClient.compare("acme", "widgets", "main", "feature")).thenReturn(compare);

        GitHubProviderAdapter adapter = new GitHubProviderAdapter(dataApiClient);
        GitCompareResult result = adapter.compareRefs(REPO, "main", "feature");

        assertThat(result.aheadBy()).isEqualTo(3);
        assertThat(result.behindBy()).isEqualTo(1);
        assertThat(result.changedFilePaths()).containsExactly("agents/oracle/agent.yaml", "tools/search/tool.yaml");
    }

    @Test
    void compareRefs_noChangedFiles_returnsEmptyList() {
        GitHubDataApiClient dataApiClient = mock(GitHubDataApiClient.class);
        GHCompare compare = mock(GHCompare.class);
        when(compare.getAheadBy()).thenReturn(0);
        when(compare.getBehindBy()).thenReturn(0);
        when(compare.getFiles()).thenReturn(new GHCommit.File[0]);
        when(dataApiClient.compare("acme", "widgets", "main", "main")).thenReturn(compare);

        GitHubProviderAdapter adapter = new GitHubProviderAdapter(dataApiClient);
        GitCompareResult result = adapter.compareRefs(REPO, "main", "main");

        assertThat(result.aheadBy()).isZero();
        assertThat(result.behindBy()).isZero();
        assertThat(result.changedFilePaths()).isEmpty();
    }
}
