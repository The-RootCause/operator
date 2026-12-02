package com.platform.githubsync.client;

import com.platform.githubsync.GitHubSyncException;
import com.platform.githubsync.app.GitHubClientFactory;
import org.kohsuke.github.GHBranch;
import org.kohsuke.github.GHCheckRun;
import org.kohsuke.github.GHCheckRunBuilder;
import org.kohsuke.github.GHCommit;
import org.kohsuke.github.GHCompare;
import org.kohsuke.github.GHContent;
import org.kohsuke.github.GHContentBuilder;
import org.kohsuke.github.GHContentUpdateResponse;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHRef;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GHTree;
import org.kohsuke.github.GitUser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

/**
 * Thin façade over {@code github-api}'s {@link GHRepository} for the Git Data API (blobs/trees/
 * commits/refs), Compare API, and Checks API calls the rest of this module needs.
 *
 * <p>In practice {@code github-api} covers all of these cleanly (unlike, say, template-repo
 * generation via raw REST), so this class does not fall back to a hand-rolled Spring
 * {@code RestClient} — it exists purely to give the rest of the module one narrow, testable seam
 * instead of scattering {@link GHRepository} builder chains everywhere, and to translate checked
 * {@link IOException}s into {@link GitHubSyncException}.
 */
public class GitHubDataApiClient {

    private final GitHubClientFactory clientFactory;

    public GitHubDataApiClient(GitHubClientFactory clientFactory) {
        this.clientFactory = clientFactory;
    }

    public GHRepository repository(String repoOwner, String repoName) {
        try {
            return clientFactory.repository(repoOwner, repoName);
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to obtain repository client for " + repoOwner + "/" + repoName, e);
        }
    }

    /** Returns the file's current content, or {@code null} if it doesn't exist at that branch. */
    public GHContent fileContentOrNull(String repoOwner, String repoName, String path, String branch) {
        try {
            return repository(repoOwner, repoName).getFileContent(path, branch);
        } catch (GHFileNotFoundException e) {
            return null;
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to fetch file content for " + path + "@" + branch, e);
        }
    }

    /**
     * Creates a new branch ref pointing at the current tip of {@code fromBranch} (a real
     * branch-from-branch fork, not a copy of file contents — used by environment "fork from").
     * Returns the new branch's commit sha, which is simply {@code fromBranch}'s current tip.
     *
     * <p>Lets {@link com.platform.githubsync.GitHubSyncException}s from resolving the repository
     * (e.g. "No GitHub App installation registered for owner/name" when no installation is
     * configured for the project) propagate unchanged — that's the same documented, expected
     * failure mode every other git-write path in this module hits.
     */
    public String createBranchFrom(String repoOwner, String repoName, String newBranch, String fromBranch) {
        try {
            GHRepository repo = repository(repoOwner, repoName);
            GHBranch source = repo.getBranch(fromBranch);
            String sha = source.getSHA1();
            repo.createRef("refs/heads/" + newBranch, sha);
            return sha;
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to fork branch " + fromBranch + " into " + newBranch
                    + " on " + repoOwner + "/" + repoName, e);
        }
    }

    /**
     * Single atomic {@code PUT contents} write, used by {@code GitHubProviderAdapter} for the
     * unprotected-environment (direct write) path. The {@code sha} builder param is the Contents
     * API's own compare-and-swap precondition — omitted entirely (not just passed as
     * {@code null}) when {@code baseContentSha} is {@code null}, since GitHub's API rejects an
     * explicit {@code sha: null} on a create just as it would reject a mismatched sha on an
     * update.
     */
    public GHContentUpdateResponse writeFileDirect(String repoOwner, String repoName, String path, String branch,
                                                     String content, String baseContentSha, String commitMessage) {
        try {
            GHContentBuilder builder = repository(repoOwner, repoName).createContent()
                    .path(path)
                    .content(content)
                    .message(commitMessage)
                    .branch(branch);
            if (baseContentSha != null) {
                builder = builder.sha(baseContentSha);
            }
            return builder.commit();
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to write " + path + " to " + repoOwner + "/" + repoName + "@" + branch, e);
        }
    }

    /**
     * Commits a single file write to an already-existing branch via the Git Data API (blob/tree/
     * commit/ref-update) — used by {@code GitHubProviderAdapter} for the scratch-branch step of
     * the protected-environment pull-request path. Unlike {@link #writeFileDirect}, this has no
     * separate compare-and-swap parameter: the branch was just created fresh by
     * {@link #createBranchFrom} moments earlier in the same {@code GitWriteService} call, so there
     * is nothing else that could have raced it.
     */
    public String commitFileToBranch(String repoOwner, String repoName, String branch, String path,
                                      String content, String commitMessage) {
        try {
            GHRepository repo = repository(repoOwner, repoName);
            GHRef branchRef = repo.getRef("heads/" + branch);
            String baseCommitSha = branchRef.getObject().getSha();
            GHCommit baseCommit = repo.getCommit(baseCommitSha);
            GHTree newTree = repo.createTree()
                    .baseTree(baseCommit.getTree().getSha())
                    .add(path, content, false)
                    .create();
            GHCommit newCommit = repo.createCommit()
                    .message(commitMessage)
                    .tree(newTree.getSha())
                    .parent(baseCommitSha)
                    .create();
            branchRef.updateTo(newCommit.getSHA1());
            return newCommit.getSHA1();
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to commit " + path + " to " + repoOwner + "/" + repoName + "@" + branch, e);
        }
    }

    /**
     * Deletes a file via the Contents API's own delete operation ({@code GHContent#delete}), used
     * by {@code GitHubProviderAdapter} for both the unprotected-environment (direct delete) and
     * scratch-branch (delete-then-PR) paths — same single-endpoint shape as
     * {@link #writeFileDirect}, just the delete verb instead of create/update. Re-fetches the file
     * at {@code branch} first (rather than trusting a caller-supplied {@link GHContent} handle) so
     * the sha baked into the delete call is genuinely current for that branch.
     */
    public GHContentUpdateResponse deleteFile(String repoOwner, String repoName, String path, String branch,
                                               String commitMessage) {
        try {
            GHContent content = repository(repoOwner, repoName).getFileContent(path, branch);
            if (content == null) {
                throw new GitHubSyncException("File not found for delete: " + path + "@" + branch);
            }
            return content.delete(commitMessage, branch);
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to delete " + path + " on " + repoOwner + "/" + repoName + "@" + branch, e);
        }
    }

    public GHPullRequest createPullRequest(String repoOwner, String repoName, String title, String headBranch,
                                            String baseBranch, String body) {
        try {
            return repository(repoOwner, repoName).createPullRequest(title, headBranch, baseBranch, body);
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to open pull request " + headBranch + " -> " + baseBranch
                    + " on " + repoOwner + "/" + repoName, e);
        }
    }

    public GHCompare compare(String repoOwner, String repoName, String base, String head) {
        try {
            return repository(repoOwner, repoName).getCompare(base, head);
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to compare " + base + "..." + head, e);
        }
    }

    /** Fetches the full recursive tree at the given commit/tree sha. */
    public GHTree treeRecursive(String repoOwner, String repoName, String sha) {
        try {
            return repository(repoOwner, repoName).getTreeRecursive(sha, 1);
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to fetch recursive tree at " + sha, e);
        }
    }

    public String commitMessage(String repoOwner, String repoName, String commitSha) {
        try {
            return repository(repoOwner, repoName).getCommit(commitSha).getCommitShortInfo().getMessage();
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to fetch commit message for " + commitSha, e);
        }
    }

    /** A single commit's human-facing metadata — used to enrich a conflict side's bare blob sha into something a person can actually read. */
    public record CommitInfo(String message, String authorName, Instant committedAt) {
    }

    /**
     * Raw text content of a git blob by its own sha — works for ANY blob reachable in the repo, no
     * branch/commit context needed (unlike {@link #fileContentOrNull}, which resolves a path at a
     * branch). Used to render a merge conflict's base/ours/theirs sides, which only ever carry a
     * bare blob sha (see {@code ConflictNotification}). Returns {@code null} rather than throwing
     * for a {@code null}/blank sha or one GitHub can no longer resolve — a real, expected outcome
     * for a conflict side this system genuinely can't cheaply resolve (see
     * {@code SyncConflictService.ConflictSide}'s own null-handling contract), not a bug.
     */
    public String blobContentOrNull(String repoOwner, String repoName, String blobSha) {
        if (blobSha == null || blobSha.isBlank()) {
            return null;
        }
        try (InputStream in = repository(repoOwner, repoName).readBlob(blobSha)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** How many of a file's most recent commits (on the given branch) to search when resolving a blob sha back to the commit that produced it — see {@link #findCommitForBlobOrNull}. */
    private static final int BLOB_HISTORY_LOOKBACK = 20;

    /**
     * Best-effort resolution of "which commit produced this exact blob at this path" — GitHub's
     * REST API has no direct blob-to-commit lookup, so this walks {@code branch}'s commit history
     * for {@code filePath} (most-recent-first, capped at {@link #BLOB_HISTORY_LOOKBACK} commits —
     * one List-commits call plus up to that many per-commit file-list calls) and matches each
     * commit's file-entry blob sha against {@code blobSha}. Cheap for the common case this backs
     * (a UI-edited YAML file with a handful of real revisions on one environment's branch); returns
     * {@code null} — never throws — when the match falls outside the lookback window, the sha is
     * {@code null}/blank, or the path/branch/repo can't be resolved. A real system where "can't
     * cheaply resolve history" is an expected, non-fatal outcome, not a bug.
     */
    public CommitInfo findCommitForBlobOrNull(String repoOwner, String repoName, String branch,
                                               String filePath, String blobSha) {
        if (blobSha == null || blobSha.isBlank() || filePath == null || branch == null) {
            return null;
        }
        try {
            GHRepository repo = repository(repoOwner, repoName);
            int scanned = 0;
            for (GHCommit commit : repo.queryCommits().path(filePath).from(branch).pageSize(BLOB_HISTORY_LOOKBACK).list()) {
                if (scanned++ >= BLOB_HISTORY_LOOKBACK) {
                    break;
                }
                for (GHCommit.File file : commit.getFiles()) {
                    if (blobSha.equals(file.getSha()) && filePath.equals(file.getFileName())) {
                        GHCommit.ShortInfo info = commit.getCommitShortInfo();
                        GitUser author = info.getAuthor();
                        Date committedDate = info.getCommitDate();
                        return new CommitInfo(
                                info.getMessage(),
                                author != null ? author.getName() : null,
                                committedDate != null ? committedDate.toInstant() : null);
                    }
                }
            }
            return null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Creates a completed, neutral-conclusion Check Run carrying a summary — used to surface conflict findings. */
    public GHCheckRun createSummaryCheckRun(String repoOwner, String repoName, String headSha,
                                             String checkName, String title, String summary) {
        try {
            return repository(repoOwner, repoName)
                    .createCheckRun(checkName, headSha)
                    .withStatus(GHCheckRun.Status.COMPLETED)
                    .withConclusion(GHCheckRun.Conclusion.NEUTRAL)
                    .add(new GHCheckRunBuilder.Output(title, summary))
                    .create();
        } catch (IOException e) {
            throw new GitHubSyncException("Failed to create check run for " + headSha, e);
        }
    }
}
