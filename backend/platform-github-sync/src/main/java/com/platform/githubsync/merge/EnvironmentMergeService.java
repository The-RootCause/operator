package com.platform.githubsync.merge;

import com.platform.sync.diff.SemanticDiffService;
import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.githubsync.GitHubSyncException;
import com.platform.githubsync.client.GitHubDataApiClient;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderPort.GitCompareResult;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.kohsuke.github.GHBranch;
import org.kohsuke.github.GHCommit;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.HttpException;

import java.io.IOException;
import java.util.List;

/**
 * Environment-to-environment merges: a git-level preview/merge over the Compare/Merges/Pulls
 * APIs. Cross-branch rename/delete conflicts of the <em>same entity</em> that git's text merge
 * can't see are {@link SemanticDiffService}'s job, layered on top of this.
 *
 * <p>{@link #mergePreview} and the pull-request path of {@link #merge} are provider-neutral, going
 * through {@link GitProviderPort#compareRefs}/{@link GitProviderPort#openChangeRequest} (resolved
 * per-call via {@link GitProviderRegistry}, keyed off the target {@link GitRef#provider()} — same
 * pattern {@code EnvironmentResyncService} already uses). The no-pull-request atomic merge path
 * ({@code merge(..., viaPullRequest=false)}) has no Gitea/GitLab equivalent — GitHub's Merges API
 * (`GHBranch.merge`) is a genuinely atomic server-side merge-commit operation neither of the other
 * two providers' REST APIs expose — so it stays hard-wired to {@link GitHubDataApiClient} directly
 * and is gated to {@link GitProvider#GITHUB} projects only, rather than the previous
 * all-or-nothing "this whole service is GitHub-only" guard the caller used to apply.
 */
public class EnvironmentMergeService {

    private final GitProviderRegistry gitProviderRegistry;
    private final GitHubDataApiClient dataApiClient;

    public EnvironmentMergeService(GitProviderRegistry gitProviderRegistry, GitHubDataApiClient dataApiClient) {
        this.gitProviderRegistry = gitProviderRegistry;
        this.dataApiClient = dataApiClient;
    }

    /**
     * A structured preview of merging {@code source} into {@code target}. {@code autoMergeable}
     * is a best-effort signal from the compare's status: not-diverged (only one side has unique
     * commits, or neither does) is trivially clean; a {@code diverged} comparison can still often
     * merge cleanly via a real three-way merge, but a plain compare alone can't say for certain —
     * the authoritative check is attempting {@link #merge}, which surfaces a real
     * {@link MergeConflict} on failure. Callers that need a firm answer before committing to a
     * merge attempt should treat {@code autoMergeable=false} on a diverged preview as "unknown",
     * not "will conflict".
     */
    public record MergePreview(int aheadBy, int behindBy, boolean diverged, boolean autoMergeable, List<String> changedFiles) {
    }

    public MergePreview mergePreview(GitRef source, GitRef target) {
        GitProviderPort port = gitProviderRegistry.forProvider(target.provider());
        GitRepoRef repo = new GitRepoRef(target.repoOwner(), target.repoName());
        GitCompareResult compare = port.compareRefs(repo, target.branch(), source.branch());
        boolean diverged = compare.aheadBy() > 0 && compare.behindBy() > 0;
        return new MergePreview(compare.aheadBy(), compare.behindBy(), diverged, !diverged, compare.changedFilePaths());
    }

    public sealed interface MergeOutcome permits MergeSucceeded, MergeConflict, MergeViaPullRequest {
    }

    public record MergeSucceeded(String mergeCommitSha) implements MergeOutcome {
    }

    /**
     * @param conflictingFiles best-effort list of files touched by the failed merge attempt (from
     *                         the compare), not a precise conflict-hunk list — genuinely resolving
     *                         a conflict still means going through the PR path/the provider's own
     *                         UI.
     */
    public record MergeConflict(List<String> conflictingFiles) implements MergeOutcome {
    }

    public record MergeViaPullRequest(int prNumber, String prUrl) implements MergeOutcome {
    }

    public MergeOutcome merge(GitRef source, GitRef target, boolean viaPullRequest) {
        if (viaPullRequest) {
            GitProviderPort port = gitProviderRegistry.forProvider(target.provider());
            GitRepoRef repo = new GitRepoRef(target.repoOwner(), target.repoName());
            try {
                GitChangeRequestRef pr = port.openChangeRequest(
                        repo, source.branch(), target.branch(),
                        "Merge " + source.branch() + " into " + target.branch(), "");
                return new MergeViaPullRequest(Integer.parseInt(pr.id()), pr.url());
            } catch (GitProviderException e) {
                throw new GitHubSyncException("Merge failed for " + source.branch() + " -> " + target.branch(), e);
            }
        }

        if (target.provider() != GitProvider.GITHUB) {
            throw new IllegalArgumentException(
                    "Merging directly without a pull request is only supported for GitHub-backed "
                            + "projects today — use the pull-request option instead.");
        }

        GHRepository repo = dataApiClient.repository(target.repoOwner(), target.repoName());
        try {
            GHBranch targetBranch = repo.getBranch(target.branch());
            GHCommit mergeCommit = targetBranch.merge(source.branch(),
                    "Merge " + source.branch() + " into " + target.branch());
            String mergeSha = mergeCommit != null ? mergeCommit.getSHA1() : repo.getBranch(target.branch()).getSHA1();
            return new MergeSucceeded(mergeSha);
        } catch (HttpException e) {
            if (e.getResponseCode() == 409) {
                MergePreview preview = mergePreview(source, target);
                return new MergeConflict(preview.changedFiles());
            }
            throw new GitHubSyncException("Merge failed for " + source.branch() + " -> " + target.branch(), e);
        } catch (IOException e) {
            throw new GitHubSyncException("Merge failed for " + source.branch() + " -> " + target.branch(), e);
        }
    }
}
