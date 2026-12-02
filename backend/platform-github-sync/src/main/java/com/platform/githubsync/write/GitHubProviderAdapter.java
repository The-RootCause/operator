package com.platform.githubsync.write;

import com.platform.domain.GitProvider;
import com.platform.githubsync.GitHubSyncException;
import com.platform.githubsync.client.GitHubDataApiClient;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderPort.GitCommitInfo;
import com.platform.sync.git.GitProviderPort.GitCompareResult;
import com.platform.sync.git.GitRepoRef;
import org.kohsuke.github.GHCommit;
import org.kohsuke.github.GHCompare;
import org.kohsuke.github.GHContent;
import org.kohsuke.github.GHContentUpdateResponse;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHTree;
import org.kohsuke.github.GHTreeEntry;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * {@link GitProviderPort} implementation backed by {@link GitHubDataApiClient} (the pre-existing
 * {@code org.kohsuke.github}-based façade this module has always used). This is a pure adapter —
 * it introduces no new GitHub-calling logic beyond what {@code GitWriteService} did directly
 * before this port existed; every call here is the exact same {@link GitHubDataApiClient} method
 * that class used to call inline. Preserves current production behavior exactly: same Contents
 * API compare-and-swap for direct writes, same Git Data API blob/tree/commit dance for the
 * scratch-branch step, same {@code createPullRequest} call.
 */
public class GitHubProviderAdapter implements GitProviderPort {

    private final GitHubDataApiClient dataApiClient;

    public GitHubProviderAdapter(GitHubDataApiClient dataApiClient) {
        this.dataApiClient = dataApiClient;
    }

    @Override
    public GitProvider provider() {
        return GitProvider.GITHUB;
    }

    @Override
    public Optional<GitFileContent> getFileContent(GitRepoRef repo, String path, String branch) {
        GHContent content = dataApiClient.fileContentOrNull(repo.owner(), repo.name(), path, branch);
        if (content == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new GitFileContent(content.getContent(), content.getSha()));
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to read content of " + path + "@" + branch
                    + " on " + repo.owner() + "/" + repo.name(), e);
        }
    }

    /**
     * Reuses {@link GitHubDataApiClient#treeRecursive}, the exact same Git Data API call {@code
     * SemanticDiffService} already relies on for a full-tree scan (branch names work anywhere
     * GitHub's Trees API documents a commit sha) — only blob entries are real files, {@code "tree"}
     * entries are subdirectories.
     */
    @Override
    public List<String> listTrackedFiles(GitRepoRef repo, String branch) {
        GHTree tree = dataApiClient.treeRecursive(repo.owner(), repo.name(), branch);
        List<String> paths = new ArrayList<>();
        for (GHTreeEntry entry : tree.getTree()) {
            if ("blob".equals(entry.getType())) {
                paths.add(entry.getPath());
            }
        }
        return paths;
    }

    @Override
    public Optional<String> branchHeadCommitSha(GitRepoRef repo, String branch) {
        try {
            return Optional.of(dataApiClient.repository(repo.owner(), repo.name()).getBranch(branch).getSHA1());
        } catch (GHFileNotFoundException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to read branch tip for " + branch
                    + " on " + repo.owner() + "/" + repo.name(), e);
        }
    }

    @Override
    public GitCommitResult writeFileDirect(GitRepoRef repo, String path, String branch, String content,
                                            String baseContentSha, String commitMessage) {
        GHContentUpdateResponse response = dataApiClient.writeFileDirect(
                repo.owner(), repo.name(), path, branch, content, baseContentSha, commitMessage);
        return new GitCommitResult(response.getCommit().getSHA1(), response.getContent().getSha());
    }

    @Override
    public String createBranch(GitRepoRef repo, String newBranch, String fromBranch) {
        return dataApiClient.createBranchFrom(repo.owner(), repo.name(), newBranch, fromBranch);
    }

    @Override
    public GitCommitResult commitFileToBranch(GitRepoRef repo, String branch, String path, String content,
                                               String baseContentSha, String commitMessage) {
        String commitSha = dataApiClient.commitFileToBranch(repo.owner(), repo.name(), branch, path, content, commitMessage);
        // The Git Data API tree/commit dance commits the whole tree in one call and doesn't hand
        // back the individual blob's own sha the way the Contents API's update response does;
        // GitWriteService's PR path never reads GitCommitResult.contentSha() from this call (only
        // GitChangeRequestRef, built afterward, matters there), so null is a correct "not
        // applicable" rather than a lossy stand-in.
        return new GitCommitResult(commitSha, null);
    }

    @Override
    public GitChangeRequestRef openChangeRequest(GitRepoRef repo, String sourceBranch, String targetBranch,
                                                  String title, String description) {
        GHPullRequest pr = dataApiClient.createPullRequest(repo.owner(), repo.name(), title, sourceBranch, targetBranch, description);
        return new GitChangeRequestRef(String.valueOf(pr.getNumber()), pr.getHtmlUrl().toString(), sourceBranch);
    }

    /**
     * Trivial 1:1 mapping onto {@link GitHubDataApiClient#compare} — the exact same {@code GET
     * /repos/{owner}/{repo}/compare/{base}...{head}} call {@code EnvironmentMergeService} already
     * used directly before this port method existed. {@code ahead_by}/{@code behind_by}/
     * {@code files[].filename} all come straight off GitHub's own Compare API response.
     */
    @Override
    public GitCompareResult compareRefs(GitRepoRef repo, String base, String head) {
        GHCompare compare = dataApiClient.compare(repo.owner(), repo.name(), base, head);
        List<String> changedFilePaths = Arrays.stream(compare.getFiles()).map(GHCommit.File::getFileName).toList();
        return new GitCompareResult(compare.getAheadBy(), compare.getBehindBy(), changedFilePaths);
    }

    @Override
    public GitCommitResult deleteFile(GitRepoRef repo, String path, String branch, String contentSha, String commitMessage) {
        GHContentUpdateResponse response = dataApiClient.deleteFile(repo.owner(), repo.name(), path, branch, commitMessage);
        // A delete response carries no new content (there is none anymore) — contentSha is
        // correctly null here, same "not applicable" convention documented on
        // commitFileToBranch's own contentSha=null return above.
        return new GitCommitResult(response.getCommit().getSHA1(), null);
    }

    /** Trivial 1:1 mapping onto {@link GitHubDataApiClient#blobContentOrNull} — the exact same Git Data API blob read {@code SyncConflictService} already used directly before this port method existed. */
    @Override
    public Optional<String> getBlobContent(GitRepoRef repo, String blobSha) {
        return Optional.ofNullable(dataApiClient.blobContentOrNull(repo.owner(), repo.name(), blobSha));
    }

    /** Trivial 1:1 mapping onto {@link GitHubDataApiClient#findCommitForBlobOrNull}. */
    @Override
    public Optional<GitCommitInfo> findCommitForBlob(GitRepoRef repo, String branch, String path, String blobSha) {
        GitHubDataApiClient.CommitInfo info =
                dataApiClient.findCommitForBlobOrNull(repo.owner(), repo.name(), branch, path, blobSha);
        return info == null ? Optional.empty()
                : Optional.of(new GitCommitInfo(info.message(), info.authorName(), info.committedAt()));
    }
}
