package com.platform.githubsync.merge;

import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.githubsync.client.GitHubDataApiClient;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHBranch;
import org.kohsuke.github.GHCommit;
import org.kohsuke.github.GHRepository;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link EnvironmentMergeService} rewired onto {@link GitProviderRegistry}: {@link
 * EnvironmentMergeService#mergePreview} and the pull-request path of {@link
 * EnvironmentMergeService#merge} now resolve a {@link GitProviderPort} per the target's {@link
 * GitRef#provider()} (proven here against both a GitHub and a Gitea fake port); the no-pull-request
 * atomic merge path stays hard-wired to {@link GitHubDataApiClient} and gated to {@link
 * GitProvider#GITHUB} only.
 */
class EnvironmentMergeServiceTest {

    private static final GitRef GITHUB_SOURCE =
            new GitRef(GitProvider.GITHUB, "acme", "widgets", "feature", null, "sha-source");
    private static final GitRef GITHUB_TARGET =
            new GitRef(GitProvider.GITHUB, "acme", "widgets", "main", null, "sha-target");
    private static final GitRef GITEA_SOURCE =
            new GitRef(GitProvider.GITEA, "platform-bot", "test-repo", "oracle-fresh", null, "sha-source");
    private static final GitRef GITEA_TARGET =
            new GitRef(GitProvider.GITEA, "platform-bot", "test-repo", "main", null, "sha-target");

    @Test
    void mergePreview_delegatesToProviderPortAndComputesDivergedFromAheadAndBehind() {
        FakeGitProviderPort githubPort = new FakeGitProviderPort(GitProvider.GITHUB);
        githubPort.compareResult = new GitProviderPort.GitCompareResult(3, 2, List.of("agents/a/agent.yaml"));
        EnvironmentMergeService service = new EnvironmentMergeService(
                new GitProviderRegistry(List.of(githubPort)), mock(GitHubDataApiClient.class));

        EnvironmentMergeService.MergePreview preview = service.mergePreview(GITHUB_SOURCE, GITHUB_TARGET);

        assertThat(preview.aheadBy()).isEqualTo(3);
        assertThat(preview.behindBy()).isEqualTo(2);
        assertThat(preview.diverged()).isTrue();
        assertThat(preview.autoMergeable()).isFalse();
        assertThat(preview.changedFiles()).containsExactly("agents/a/agent.yaml");
        // base=target, head=source, per the pre-existing convention this preserves.
        assertThat(githubPort.lastCompareBase).isEqualTo("main");
        assertThat(githubPort.lastCompareHead).isEqualTo("feature");
    }

    @Test
    void mergePreview_notDivergedWhenOnlyOneSideHasUniqueCommits() {
        FakeGitProviderPort githubPort = new FakeGitProviderPort(GitProvider.GITHUB);
        githubPort.compareResult = new GitProviderPort.GitCompareResult(4, 0, List.of());
        EnvironmentMergeService service = new EnvironmentMergeService(
                new GitProviderRegistry(List.of(githubPort)), mock(GitHubDataApiClient.class));

        EnvironmentMergeService.MergePreview preview = service.mergePreview(GITHUB_SOURCE, GITHUB_TARGET);

        assertThat(preview.diverged()).isFalse();
        assertThat(preview.autoMergeable()).isTrue();
    }

    @Test
    void mergePreview_resolvesProviderFromTargetGitRef_giteaWorksTooNotJustGithub() {
        FakeGitProviderPort giteaPort = new FakeGitProviderPort(GitProvider.GITEA);
        giteaPort.compareResult = new GitProviderPort.GitCompareResult(1, 0, List.of("tools/x/tool.yaml"));
        EnvironmentMergeService service = new EnvironmentMergeService(
                new GitProviderRegistry(List.of(giteaPort)), mock(GitHubDataApiClient.class));

        EnvironmentMergeService.MergePreview preview = service.mergePreview(GITEA_SOURCE, GITEA_TARGET);

        assertThat(preview.aheadBy()).isEqualTo(1);
        assertThat(preview.changedFiles()).containsExactly("tools/x/tool.yaml");
    }

    @Test
    void merge_viaPullRequest_delegatesToProviderPortOpenChangeRequest_forGitea() {
        FakeGitProviderPort giteaPort = new FakeGitProviderPort(GitProvider.GITEA);
        EnvironmentMergeService service = new EnvironmentMergeService(
                new GitProviderRegistry(List.of(giteaPort)), mock(GitHubDataApiClient.class));

        EnvironmentMergeService.MergeOutcome outcome = service.merge(GITEA_SOURCE, GITEA_TARGET, true);

        assertThat(outcome).isInstanceOf(EnvironmentMergeService.MergeViaPullRequest.class);
        EnvironmentMergeService.MergeViaPullRequest pr = (EnvironmentMergeService.MergeViaPullRequest) outcome;
        assertThat(pr.prNumber()).isEqualTo(7);
        assertThat(pr.prUrl()).isEqualTo("https://gitea.example/platform-bot/test-repo/pulls/7");
        assertThat(giteaPort.openChangeRequestCalls.get()).isEqualTo(1);
    }

    @Test
    void merge_directWithoutPullRequest_nonGithubProvider_throwsClearIllegalArgumentException() {
        FakeGitProviderPort giteaPort = new FakeGitProviderPort(GitProvider.GITEA);
        EnvironmentMergeService service = new EnvironmentMergeService(
                new GitProviderRegistry(List.of(giteaPort)), mock(GitHubDataApiClient.class));

        assertThatThrownBy(() -> service.merge(GITEA_SOURCE, GITEA_TARGET, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("only supported for GitHub-backed projects today");
        assertThat(giteaPort.openChangeRequestCalls.get()).isZero();
    }

    @Test
    void merge_directWithoutPullRequest_github_stillUsesTheAtomicMergesApi() throws IOException {
        GitHubDataApiClient dataApiClient = mock(GitHubDataApiClient.class);
        GHRepository repo = mock(GHRepository.class);
        GHBranch branch = mock(GHBranch.class);
        GHCommit mergeCommit = mock(GHCommit.class);
        when(dataApiClient.repository("acme", "widgets")).thenReturn(repo);
        when(repo.getBranch("main")).thenReturn(branch);
        when(branch.merge("feature", "Merge feature into main")).thenReturn(mergeCommit);
        when(mergeCommit.getSHA1()).thenReturn("merge-commit-sha");

        EnvironmentMergeService service = new EnvironmentMergeService(
                new GitProviderRegistry(List.of(new FakeGitProviderPort(GitProvider.GITHUB))), dataApiClient);

        EnvironmentMergeService.MergeOutcome outcome = service.merge(GITHUB_SOURCE, GITHUB_TARGET, false);

        assertThat(outcome).isInstanceOf(EnvironmentMergeService.MergeSucceeded.class);
        assertThat(((EnvironmentMergeService.MergeSucceeded) outcome).mergeCommitSha()).isEqualTo("merge-commit-sha");
    }

    /** Minimal in-memory {@link GitProviderPort}, mirroring GitWriteServiceTest's own fake. */
    private static final class FakeGitProviderPort implements GitProviderPort {
        private final GitProvider provider;
        GitProviderPort.GitCompareResult compareResult = new GitProviderPort.GitCompareResult(0, 0, List.of());
        String lastCompareBase;
        String lastCompareHead;
        final AtomicInteger openChangeRequestCalls = new AtomicInteger();

        private FakeGitProviderPort(GitProvider provider) {
            this.provider = provider;
        }

        @Override
        public GitProvider provider() {
            return provider;
        }

        @Override
        public Optional<GitFileContent> getFileContent(GitRepoRef repo, String path, String branch) {
            return Optional.empty();
        }

        @Override
        public List<String> listTrackedFiles(GitRepoRef repo, String branch) {
            return List.of();
        }

        @Override
        public Optional<String> branchHeadCommitSha(GitRepoRef repo, String branch) {
            return Optional.empty();
        }

        @Override
        public GitCommitResult writeFileDirect(GitRepoRef repo, String path, String branch, String content,
                                                String baseContentSha, String commitMessage) {
            throw new UnsupportedOperationException("not exercised by EnvironmentMergeServiceTest");
        }

        @Override
        public String createBranch(GitRepoRef repo, String newBranch, String fromBranch) {
            throw new UnsupportedOperationException("not exercised by EnvironmentMergeServiceTest");
        }

        @Override
        public GitCommitResult commitFileToBranch(GitRepoRef repo, String branch, String path, String content,
                                                   String baseContentSha, String commitMessage) {
            throw new UnsupportedOperationException("not exercised by EnvironmentMergeServiceTest");
        }

        @Override
        public GitChangeRequestRef openChangeRequest(GitRepoRef repo, String sourceBranch, String targetBranch,
                                                      String title, String description) {
            openChangeRequestCalls.incrementAndGet();
            return new GitChangeRequestRef("7", "https://gitea.example/" + repo.owner() + "/" + repo.name() + "/pulls/7", sourceBranch);
        }

        @Override
        public GitProviderPort.GitCompareResult compareRefs(GitRepoRef repo, String base, String head) {
            lastCompareBase = base;
            lastCompareHead = head;
            return compareResult;
        }

        @Override
        public GitCommitResult deleteFile(GitRepoRef repo, String path, String branch, String contentSha, String commitMessage) {
            throw new UnsupportedOperationException("not exercised by EnvironmentMergeServiceTest");
        }

        @Override
        public Optional<String> getBlobContent(GitRepoRef repo, String blobSha) {
            throw new UnsupportedOperationException("not exercised by EnvironmentMergeServiceTest");
        }

        @Override
        public Optional<GitProviderPort.GitCommitInfo> findCommitForBlob(
                GitRepoRef repo, String branch, String path, String blobSha) {
            throw new UnsupportedOperationException("not exercised by EnvironmentMergeServiceTest");
        }
    }
}
