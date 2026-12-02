package com.platform.sync.git;

import com.platform.domain.GitProvider;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Provider-neutral git hosting operations the UI-edit &rarr; git write path needs — implemented
 * once per {@link GitProvider} (GitHub via {@code org.kohsuke.github} in
 * {@code platform-github-sync}, GitLab and Gitea via a plain Spring {@code RestClient} against
 * their REST APIs in {@code platform-gitlab-sync}/{@code platform-gitea-sync}) and selected per
 * project by {@link GitProviderRegistry}. No {@code GH*}/GitLab/Gitea SDK type appears in this
 * interface or its DTOs ({@link GitRepoRef}, {@link GitFileContent}, {@link GitCommitResult},
 * {@link GitChangeRequestRef}) — that is the whole point of the seam.
 *
 * <p>{@code GitWriteService} ({@code com.platform.sync.write}, provider-agnostic) is the sole
 * orchestrator of these five
 * operations: it does the per-file optimistic-concurrency comparison itself (via
 * {@link #getFileContent}) before ever calling a write method, so implementations do not need to
 * re-implement compare-and-swap semantics beyond what's noted per method below.
 */
public interface GitProviderPort {

    /** Which provider this implementation talks to — used by {@link GitProviderRegistry} to build its map. */
    GitProvider provider();

    /**
     * The file's current content and content-sha at {@code branch}, or empty if the file does not
     * exist there. Never throws for "file not found" — only for a genuine transport/API failure
     * ({@link GitProviderException}).
     */
    Optional<GitFileContent> getFileContent(GitRepoRef repo, String path, String branch);

    /**
     * Every file path in the repo at {@code branch}, recursively — added specifically so a caller
     * can discover a branch's existing tracked config files (e.g. {@code agents/*&#47;agent.yaml})
     * without already knowing their names, the one capability {@link #getFileContent}'s
     * single-known-path shape can't provide. Existed nowhere on this port before: {@code
     * GitSyncEventHandler} (the backend's only pre-existing "parse git files into Postgres" code
     * path) only ever processes a webhook push's own {@code changedFilePaths} — it has never been
     * able to ingest a branch's pre-existing content, for either provider (without this, a branch
     * with hand-authored/externally-pushed files sits there fully unparsed, indefinitely, with
     * nothing in the backend ever discovering it). This method plus {@code
     * EnvironmentResyncService} close that gap. Order is provider-defined (not guaranteed
     * alphabetical/breadth-first); callers that need "every {@code agents/*&#47;agent.yaml}" should
     * filter/glob the returned paths themselves rather than assume an order.
     */
    List<String> listTrackedFiles(GitRepoRef repo, String branch);

    /**
     * {@code branch}'s current tip commit sha, or empty if no branch by that name exists — same
     * not-found convention as {@link #getFileContent} (never throws for "doesn't exist," only for
     * a genuine transport/API failure). Two callers: {@code EnvironmentResyncService} (a discovered
     * file's blob sha from {@link #getFileContent} identifies that one file's content, but the
     * entity row convention — every git-backed row carries {@code source_commit_sha} alongside
     * {@code source_blob_sha}, see {@code platform-persistence/CLAUDE.md} — also wants the commit a
     * resync observed), and {@code EnvironmentService.create} (to detect "this branch name
     * already exists" — e.g. pointing a new environment at a branch authored outside the app
     * entirely — and use its real tip instead of calling {@link #createBranch}, which fails outright
     * against an already-existing branch name on every provider).
     */
    Optional<String> branchHeadCommitSha(GitRepoRef repo, String branch);

    /**
     * Writes {@code content} to {@code path} on {@code branch} directly (no intermediate branch or
     * pull/merge request) — the unprotected-environment path. {@code baseContentSha} is the
     * content-sha the caller last observed (from {@link #getFileContent}, or {@code null} when
     * creating a brand-new file); implementations should pass it through to the provider's own
     * update API as a compare-and-swap precondition where the provider supports one (GitHub's
     * Contents API {@code sha} param does; where a provider's API has no equivalent
     * server-side check, the caller's own {@link #getFileContent}-then-compare immediately before
     * this call is the only guard — documented per-adapter where that's the case).
     */
    GitCommitResult writeFileDirect(GitRepoRef repo, String path, String branch, String content,
                                     String baseContentSha, String commitMessage);

    /**
     * Creates {@code newBranch} pointing at the current tip of {@code fromBranch}. Returns that
     * tip's commit sha (the new branch's initial position).
     */
    String createBranch(GitRepoRef repo, String newBranch, String fromBranch);

    /**
     * Commits a single file write to an already-existing branch — the scratch-branch step of the
     * protected-environment pull/merge-request path, called after {@link #createBranch}.
     * {@code baseContentSha} follows the same convention as {@link #writeFileDirect} ({@code null}
     * for a new file).
     */
    GitCommitResult commitFileToBranch(GitRepoRef repo, String branch, String path, String content,
                                        String baseContentSha, String commitMessage);

    /** Opens a pull/merge request proposing {@code sourceBranch} be merged into {@code targetBranch}. */
    GitChangeRequestRef openChangeRequest(GitRepoRef repo, String sourceBranch, String targetBranch,
                                           String title, String description);

    /**
     * Compares {@code base} against {@code head} (branch names, tags, or commit shas) — how many
     * commits {@code head} is ahead of/behind {@code base}, and which file paths differ between the
     * two trees. Added for the environment-merge preview/semantic-diff engine
     * ({@code platform-github-sync}'s {@code EnvironmentMergeService}), the first consumer of this
     * port outside the UI-edit write path.
     *
     * <p>Implementations vary in how directly the underlying API supports this: GitHub's Compare
     * API ({@code GET /repos/{owner}/{repo}/compare/{base}...{head}}) returns {@code ahead_by}/
     * {@code behind_by}/{@code files[]} directly in one call — {@code GitHubProviderAdapter} maps
     * that 1:1. Gitea's compare endpoint (same URL shape, confirmed live against a running
     * instance) returns only {@code {total_commits, commits: [{..., files: [...]}]}} — no direct
     * ahead/behind fields — so {@code GiteaProviderAdapter} derives {@code aheadBy}/{@code behindBy}
     * via two calls (compare(base, head) for commits/files unique to {@code head}, compare(head,
     * base) for the count unique to {@code base}), unioning the first call's per-commit
     * {@code files[].filename} for {@code changedFilePaths}.
     */
    GitCompareResult compareRefs(GitRepoRef repo, String base, String head);

    /**
     * @param aheadBy          how many commits {@code head} has that {@code base} doesn't
     * @param behindBy         how many commits {@code base} has that {@code head} doesn't
     * @param changedFilePaths every file path that differs between the two trees (union across the
     *                         commits unique to {@code head}, provider order otherwise unspecified)
     */
    record GitCompareResult(int aheadBy, int behindBy, List<String> changedFilePaths) {
    }

    /**
     * Deletes {@code path} from {@code branch} in a single commit — the git-primary counterpart to
     * {@link #writeFileDirect}/{@link #commitFileToBranch} for removing an entity's file entirely
     * (e.g. a tool/agent delete) rather than updating its content. {@code contentSha} is the file's
     * current content-sha (from {@link #getFileContent}), passed through as a compare-and-swap
     * precondition on providers that support one, same convention as the write methods above.
     * Callers resolve {@link #getFileContent} first to confirm the file exists and obtain this sha
     * — implementations may assume it is present and are not required to re-check existence.
     */
    GitCommitResult deleteFile(GitRepoRef repo, String path, String branch, String contentSha, String commitMessage);

    /**
     * Raw text content of a git blob by its own sha — works for any blob reachable in the repo, no
     * branch/commit context needed (unlike {@link #getFileContent}, which resolves a path at a
     * branch). Added for {@code SyncConflictService.detail}, which renders a merge conflict's
     * base/ours/theirs sides from nothing but bare blob shas (see {@code ConflictNotification}'s own
     * doc comment). Returns {@link Optional#empty()} for a {@code null}/blank sha or one the
     * provider can no longer resolve — a real, expected outcome for a conflict side this system
     * genuinely can't cheaply resolve, not a bug; a genuine transport/API failure still throws
     * {@link GitProviderException}, same not-found-vs-failure convention as every other method on
     * this port.
     */
    Optional<String> getBlobContent(GitRepoRef repo, String blobSha);

    /** A single commit's human-facing metadata — used to enrich a conflict side's bare blob sha into something a person can actually read. */
    record GitCommitInfo(String message, String authorName, Instant committedAt) {
    }

    /**
     * Best-effort resolution of "which commit on {@code branch} produced this exact blob at {@code
     * path}" — neither GitHub's nor Gitea's REST API has a direct blob-to-commit lookup, so every
     * implementation walks a bounded window of {@code path}'s most-recent commit history on {@code
     * branch} and matches each commit's file entry against {@code blobSha}, giving up (returning
     * {@link Optional#empty()}, never throwing) once the window is exhausted — see
     * {@code GitHubProviderAdapter}/{@code GiteaProviderAdapter}'s own javadoc for exactly how each
     * one matches a commit (GitHub's per-commit file list already carries a blob sha to compare
     * directly; Gitea's does not, so that adapter re-fetches the file's content-sha at each
     * candidate commit instead). Added for {@code SyncConflictService.detail} alongside
     * {@link #getBlobContent}.
     */
    Optional<GitCommitInfo> findCommitForBlob(GitRepoRef repo, String branch, String path, String blobSha);

    /** Outcome of {@link #ensurePushWebhook}. */
    enum WebhookRegistration {
        /** No hook pointed at the URL yet; one was created. */
        CREATED,
        /** A hook with the same URL already existed; its secret/events were refreshed in place. */
        UPDATED,
        /** This provider has no API-driven hook registration here (e.g. GitHub, where the App owns the webhook). */
        UNSUPPORTED
    }

    /**
     * Idempotently registers a repository push webhook pointing at {@code callbackUrl}, signed or
     * authenticated with {@code secret} (Gitea: HMAC-SHA256 key; GitLab: the shared
     * {@code X-Gitlab-Token}). If a hook with exactly that URL already exists it is updated in
     * place (new secret, push events, active) rather than duplicated. Default: {@link
     * WebhookRegistration#UNSUPPORTED} with no API call — GitHub's webhook belongs to the GitHub
     * App itself, not a per-repo hook. Failures throw {@link GitProviderException}; callers treat
     * registration as best-effort.
     */
    default WebhookRegistration ensurePushWebhook(GitRepoRef repo, String callbackUrl, String secret) {
        return WebhookRegistration.UNSUPPORTED;
    }
}
