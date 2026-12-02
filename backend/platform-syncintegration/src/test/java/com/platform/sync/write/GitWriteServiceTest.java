package com.platform.sync.write;

import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Locks in {@link GitWriteService}'s orchestration behavior against an in-memory fake
 * {@link GitProviderPort} — the same three outcomes (stale-base / direct-commit / pull-request)
 * this class produced back when it talked to {@code GitHubDataApiClient} directly, now driven
 * through the provider-neutral port instead. A real, live-verified exercise of the actual
 * production adapter (GitHub) and the local test adapter (Gitea) happens separately (see
 * {@code backend/CLAUDE.md}'s "GitProviderPort" section); this test's job is purely to prove the
 * per-file compare-and-swap + direct-vs-pull-request branching logic itself, independent of which
 * provider is behind the port.
 */
class GitWriteServiceTest {

    private static final GitRepoRef REPO = new GitRepoRef("acme", "widgets");
    private static final GitRef TARGET = new GitRef(GitProvider.GITHUB, "acme", "widgets", "main", "agents/a/agent.yaml", null);

    private static final GitRef SKILL = new GitRef(GitProvider.GITHUB, "acme", "widgets", "main", "skills/tone/SKILL.md", null);

    @Test
    void proposeFilesWritesChangedFilesAndDeletesRemovedOnes() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("skills/tone/SKILL.md", new GitFileContent("old", "sha-skill"));
        port.files.put("skills/tone/references/same.md", new GitFileContent("same", "sha-same"));
        port.files.put("skills/tone/references/old.md", new GitFileContent("gone", "sha-old"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        java.util.Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("skills/tone/SKILL.md", "new");
        files.put("skills/tone/references/same.md", "same");
        files.put("skills/tone/references/new.md", "fresh");
        GitWriteService.WriteResult result = service.proposeFiles(new GitWriteService.FilesChangeCommand(
                SKILL, files, java.util.Set.of("skills/tone/references/old.md"), "sha-skill", false, "update", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.DirectCommitResult.class);
        assertThat(port.writeFileDirectCalls.get()).isEqualTo(2); // unchanged reference skipped
        assertThat(port.deleteFileCalls.get()).isEqualTo(1);
        assertThat(port.files).doesNotContainKey("skills/tone/references/old.md").containsKey("skills/tone/references/new.md");
    }

    @Test
    void proposeFilesChecksThePrimaryFileAndUsesOnePullRequest() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("skills/tone/SKILL.md", new GitFileContent("old", "sha-skill"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult stale = service.proposeFiles(new GitWriteService.FilesChangeCommand(
                SKILL, java.util.Map.of("skills/tone/SKILL.md", "new"), java.util.Set.of(), "sha-other", true, "u", UUID.randomUUID()));
        assertThat(stale).isInstanceOf(GitWriteService.StaleBaseResult.class);

        java.util.Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("skills/tone/SKILL.md", "new");
        files.put("skills/tone/references/a.md", "A");
        GitWriteService.WriteResult pr = service.proposeFiles(new GitWriteService.FilesChangeCommand(
                SKILL, files, java.util.Set.of(), "sha-skill", true, "u", UUID.randomUUID()));
        assertThat(pr).isInstanceOf(GitWriteService.PullRequestResult.class);
        assertThat(port.createBranchCalls.get()).isEqualTo(1);
        assertThat(port.commitFileToBranchCalls.get()).isEqualTo(2);
        assertThat(port.openChangeRequestCalls.get()).isEqualTo(1);
    }

    @Test
    void staleBaseIsDetectedBeforeAnyWrite() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("agents/a/agent.yaml", new GitFileContent("old content", "sha-current"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult result = service.proposeChange(new GitWriteService.ProposeChangeCommand(
                TARGET, "new content", "sha-stale", false, "update", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.StaleBaseResult.class);
        GitWriteService.StaleBaseResult stale = (GitWriteService.StaleBaseResult) result;
        assertThat(stale.currentBlobSha()).isEqualTo("sha-current");
        assertThat(stale.yourBaseSha()).isEqualTo("sha-stale");
        assertThat(port.writeFileDirectCalls.get()).isZero();
        assertThat(port.createBranchCalls.get()).isZero();
    }

    @Test
    void unprotectedEnvironmentWritesDirectly() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("agents/a/agent.yaml", new GitFileContent("old content", "sha-current"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult result = service.proposeChange(new GitWriteService.ProposeChangeCommand(
                TARGET, "new content", "sha-current", false, "update", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.DirectCommitResult.class);
        assertThat(port.writeFileDirectCalls.get()).isEqualTo(1);
        assertThat(port.createBranchCalls.get()).isZero();
        assertThat(port.openChangeRequestCalls.get()).isZero();
    }

    @Test
    void protectedEnvironmentOpensAPullRequestViaAScratchBranch() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("agents/a/agent.yaml", new GitFileContent("old content", "sha-current"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult result = service.proposeChange(new GitWriteService.ProposeChangeCommand(
                TARGET, "new content", "sha-current", true, "update", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.PullRequestResult.class);
        GitWriteService.PullRequestResult pr = (GitWriteService.PullRequestResult) result;
        assertThat(pr.prNumber()).isEqualTo(42);
        assertThat(pr.branchName()).startsWith("sync/");
        assertThat(port.writeFileDirectCalls.get()).isZero();
        assertThat(port.createBranchCalls.get()).isEqualTo(1);
        assertThat(port.commitFileToBranchCalls.get()).isEqualTo(1);
        assertThat(port.openChangeRequestCalls.get()).isEqualTo(1);
    }

    @Test
    void deleteFile_staleBaseIsDetectedBeforeAnyDelete() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("agents/a/agent.yaml", new GitFileContent("content", "sha-current"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult result = service.deleteFile(new GitWriteService.DeleteChangeCommand(
                TARGET, "sha-stale", false, "delete", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.StaleBaseResult.class);
        GitWriteService.StaleBaseResult stale = (GitWriteService.StaleBaseResult) result;
        assertThat(stale.currentBlobSha()).isEqualTo("sha-current");
        assertThat(port.deleteFileCalls.get()).isZero();
    }

    @Test
    void deleteFile_unprotectedEnvironmentDeletesDirectly() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("agents/a/agent.yaml", new GitFileContent("content", "sha-current"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult result = service.deleteFile(new GitWriteService.DeleteChangeCommand(
                TARGET, "sha-current", false, "delete", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.DirectCommitResult.class);
        assertThat(port.deleteFileCalls.get()).isEqualTo(1);
        assertThat(port.files).doesNotContainKey("agents/a/agent.yaml");
    }

    @Test
    void deleteFile_nullBaseBlobShaSkipsStaleBaseCheckAndUsesCurrentSha() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("agents/a/agent.yaml", new GitFileContent("content", "sha-current"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult result = service.deleteFile(new GitWriteService.DeleteChangeCommand(
                TARGET, null, false, "delete", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.DirectCommitResult.class);
        assertThat(port.deleteFileCalls.get()).isEqualTo(1);
    }

    @Test
    void deleteFile_missingFileIsAnIdempotentNoOpSuccess() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult result = service.deleteFile(new GitWriteService.DeleteChangeCommand(
                TARGET, null, false, "delete", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.DirectCommitResult.class);
        assertThat(port.deleteFileCalls.get()).isZero();
    }

    @Test
    void deleteFile_protectedEnvironmentOpensAPullRequestViaAScratchBranch() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITHUB);
        port.files.put("agents/a/agent.yaml", new GitFileContent("content", "sha-current"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(port)));

        GitWriteService.WriteResult result = service.deleteFile(new GitWriteService.DeleteChangeCommand(
                TARGET, "sha-current", true, "delete", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.PullRequestResult.class);
        GitWriteService.PullRequestResult pr = (GitWriteService.PullRequestResult) result;
        assertThat(pr.branchName()).startsWith("sync/");
        assertThat(port.createBranchCalls.get()).isEqualTo(1);
        assertThat(port.deleteFileCalls.get()).isEqualTo(1);
        assertThat(port.openChangeRequestCalls.get()).isEqualTo(1);
    }

    @Test
    void resolvesTheProviderFromTheTargetsGitRefRatherThanAlwaysGithub() {
        FakeGitProviderPort githubPort = new FakeGitProviderPort(GitProvider.GITHUB);
        FakeGitProviderPort giteaPort = new FakeGitProviderPort(GitProvider.GITEA);
        giteaPort.files.put("agents/a/agent.yaml", new GitFileContent("old", "sha-current"));
        GitWriteService service = new GitWriteService(new GitProviderRegistry(List.of(githubPort, giteaPort)));

        GitRef giteaTarget = new GitRef(GitProvider.GITEA, "acme", "widgets", "main", "agents/a/agent.yaml", null);
        service.proposeChange(new GitWriteService.ProposeChangeCommand(
                giteaTarget, "new content", "sha-current", false, "update", UUID.randomUUID()));

        assertThat(giteaPort.writeFileDirectCalls.get()).isEqualTo(1);
        assertThat(githubPort.writeFileDirectCalls.get()).isZero();
    }

    /** Minimal in-memory {@link GitProviderPort} exercising exactly the behavior GitWriteService depends on. */
    private static final class FakeGitProviderPort implements GitProviderPort {
        private final GitProvider provider;
        final java.util.Map<String, GitFileContent> files = new java.util.HashMap<>();
        final AtomicInteger writeFileDirectCalls = new AtomicInteger();
        final AtomicInteger createBranchCalls = new AtomicInteger();
        final AtomicInteger commitFileToBranchCalls = new AtomicInteger();
        final AtomicInteger openChangeRequestCalls = new AtomicInteger();
        final AtomicInteger deleteFileCalls = new AtomicInteger();

        private FakeGitProviderPort(GitProvider provider) {
            this.provider = provider;
        }

        @Override
        public GitProvider provider() {
            return provider;
        }

        @Override
        public Optional<GitFileContent> getFileContent(GitRepoRef repo, String path, String branch) {
            return Optional.ofNullable(files.get(path));
        }

        @Override
        public GitCommitResult writeFileDirect(GitRepoRef repo, String path, String branch, String content,
                                                String baseContentSha, String commitMessage) {
            writeFileDirectCalls.incrementAndGet();
            GitFileContent existing = files.get(path);
            String existingSha = existing == null ? null : existing.contentSha();
            if (!Objects.equals(existingSha, baseContentSha)) {
                throw new IllegalStateException("compare-and-swap violated in fake adapter");
            }
            files.put(path, new GitFileContent(content, "sha-new"));
            return new GitCommitResult("commit-new", "sha-new");
        }

        @Override
        public String createBranch(GitRepoRef repo, String newBranch, String fromBranch) {
            createBranchCalls.incrementAndGet();
            return "commit-base";
        }

        @Override
        public GitCommitResult commitFileToBranch(GitRepoRef repo, String branch, String path, String content,
                                                   String baseContentSha, String commitMessage) {
            commitFileToBranchCalls.incrementAndGet();
            return new GitCommitResult("commit-scratch", null);
        }

        @Override
        public GitChangeRequestRef openChangeRequest(GitRepoRef repo, String sourceBranch, String targetBranch,
                                                      String title, String description) {
            openChangeRequestCalls.incrementAndGet();
            return new GitChangeRequestRef("42", "https://example.invalid/pr/42", sourceBranch);
        }

        @Override
        public GitCommitResult deleteFile(GitRepoRef repo, String path, String branch, String contentSha, String commitMessage) {
            deleteFileCalls.incrementAndGet();
            GitFileContent existing = files.get(path);
            String existingSha = existing == null ? null : existing.contentSha();
            if (!Objects.equals(existingSha, contentSha)) {
                throw new IllegalStateException("compare-and-swap violated in fake adapter");
            }
            files.remove(path);
            return new GitCommitResult("commit-deleted", null);
        }

        @Override
        public java.util.List<String> listTrackedFiles(GitRepoRef repo, String branch) {
            return java.util.List.copyOf(files.keySet());
        }

        @Override
        public Optional<String> branchHeadCommitSha(GitRepoRef repo, String branch) {
            return Optional.of("commit-base");
        }

        @Override
        public com.platform.sync.git.GitProviderPort.GitCompareResult compareRefs(GitRepoRef repo, String base, String head) {
            throw new UnsupportedOperationException("not exercised by GitWriteServiceTest");
        }

        @Override
        public Optional<String> getBlobContent(GitRepoRef repo, String blobSha) {
            throw new UnsupportedOperationException("not exercised by GitWriteServiceTest");
        }

        @Override
        public Optional<com.platform.sync.git.GitProviderPort.GitCommitInfo> findCommitForBlob(
                GitRepoRef repo, String branch, String path, String blobSha) {
            throw new UnsupportedOperationException("not exercised by GitWriteServiceTest");
        }
    }
}
