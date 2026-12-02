package com.platform.sync.write;

import com.platform.domain.GitRef;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The UI-edit &rarr; git write path. Compares the caller's {@code baseBlobSha} against the
 * target file's <em>current</em> content-sha (per-file granularity, not whole-branch HEAD — so
 * two concurrent edits to unrelated files never spuriously collide) before writing anything; on a
 * mismatch, returns {@link StaleBaseResult} without touching git.
 *
 * <p>When the base matches: an unprotected environment gets a single direct write (a compare-
 * and-swap on the provider's own update API where it has one); a protected environment gets a
 * scratch branch, a single-file commit onto it, and a pull/merge request opened against the
 * target branch.
 *
 * <p><b>Provider-agnostic</b> — it depends only on {@link GitProviderPort} (resolved per call
 * from {@code target.provider()} via {@link GitProviderRegistry}, never on GitHub-specific types
 * directly), which is why it lives in {@code platform-syncintegration} next to the port rather
 * than in a provider adapter module.
 */
public class GitWriteService {

    private final GitProviderRegistry providerRegistry;

    public GitWriteService(GitProviderRegistry providerRegistry) {
        this.providerRegistry = providerRegistry;
    }

    public WriteResult proposeChange(ProposeChangeCommand command) {
        GitRef target = command.target();
        GitProviderPort port = providerRegistry.forProvider(target.provider());
        GitRepoRef repo = new GitRepoRef(target.repoOwner(), target.repoName());

        Optional<GitFileContent> current = port.getFileContent(repo, target.path(), target.branch());
        String currentContentSha = current.map(GitFileContent::contentSha).orElse(null);

        if (!Objects.equals(currentContentSha, command.baseBlobSha())) {
            return new StaleBaseResult(currentContentSha, command.baseBlobSha());
        }

        String commitMessage = CorrelationTrailer.append(command.commitMessage(), command.correlationId());

        return command.protectedEnvironment()
                ? writeViaChangeRequest(port, repo, target, command, commitMessage)
                : writeDirect(port, repo, target, command, commitMessage);
    }

    private DirectCommitResult writeDirect(GitProviderPort port, GitRepoRef repo, GitRef target,
                                            ProposeChangeCommand command, String commitMessage) {
        GitCommitResult result = port.writeFileDirect(
                repo, target.path(), target.branch(), command.yamlContent(), command.baseBlobSha(), commitMessage);
        return new DirectCommitResult(result.commitSha(), result.contentSha());
    }

    private PullRequestResult writeViaChangeRequest(GitProviderPort port, GitRepoRef repo, GitRef target,
                                                     ProposeChangeCommand command, String commitMessage) {
        String branchName = "sync/" + shortId(command.correlationId());

        port.createBranch(repo, branchName, target.branch());
        port.commitFileToBranch(repo, branchName, target.path(), command.yamlContent(), command.baseBlobSha(), commitMessage);

        GitChangeRequestRef changeRequest = port.openChangeRequest(
                repo, branchName, target.branch(), "platform-sync: update " + target.path(), commitMessage);

        return new PullRequestResult(Integer.parseInt(changeRequest.id()), changeRequest.url(), branchName);
    }

    /**
     * The delete counterpart to {@link #proposeChange}: same per-file compare-and-swap (via
     * {@link #getFileContent}) before touching anything, same direct-vs-pull-request branching on
     * {@code protectedEnvironment}. Unlike a write, there is no new content to check for
     * pre-existence — if the file is already gone at {@code branch}, this is treated as an
     * idempotent no-op success (a {@link DirectCommitResult} with both shas {@code null}) rather
     * than an error, since the caller's own git-primary row is presumably about to be deleted
     * either way. {@code command.baseBlobSha()} is optional here (unlike {@code proposeChange}'s,
     * which is always meaningful): when {@code null}, no stale-base comparison is made and the
     * file's current sha (from {@link #getFileContent}) is used directly as the delete's own
     * compare-and-swap precondition — callers with no previously-observed sha (e.g. a tool whose
     * row was never anchored to a direct-commit sha, only ever a PR) can still delete the file
     * that's actually there.
     */
    public WriteResult deleteFile(DeleteChangeCommand command) {
        GitRef target = command.target();
        GitProviderPort port = providerRegistry.forProvider(target.provider());
        GitRepoRef repo = new GitRepoRef(target.repoOwner(), target.repoName());

        Optional<GitFileContent> current = port.getFileContent(repo, target.path(), target.branch());
        if (current.isEmpty()) {
            return new DirectCommitResult(null, null);
        }
        String currentContentSha = current.get().contentSha();
        if (command.baseBlobSha() != null && !Objects.equals(currentContentSha, command.baseBlobSha())) {
            return new StaleBaseResult(currentContentSha, command.baseBlobSha());
        }

        String commitMessage = CorrelationTrailer.append(command.commitMessage(), command.correlationId());

        return command.protectedEnvironment()
                ? deleteViaChangeRequest(port, repo, target, currentContentSha, commitMessage, command.correlationId())
                : deleteDirect(port, repo, target, currentContentSha, commitMessage);
    }

    private DirectCommitResult deleteDirect(GitProviderPort port, GitRepoRef repo, GitRef target,
                                             String contentSha, String commitMessage) {
        GitCommitResult result = port.deleteFile(repo, target.path(), target.branch(), contentSha, commitMessage);
        return new DirectCommitResult(result.commitSha(), result.contentSha());
    }

    private PullRequestResult deleteViaChangeRequest(GitProviderPort port, GitRepoRef repo, GitRef target,
                                                      String contentSha, String commitMessage, UUID correlationId) {
        String branchName = "sync/" + shortId(correlationId);

        port.createBranch(repo, branchName, target.branch());
        port.deleteFile(repo, target.path(), branchName, contentSha, commitMessage);

        GitChangeRequestRef changeRequest = port.openChangeRequest(
                repo, branchName, target.branch(), "platform-sync: delete " + target.path(), commitMessage);

        return new PullRequestResult(Integer.parseInt(changeRequest.id()), changeRequest.url(), branchName);
    }

    /**
     * A change spanning several files of one definition (a skill folder: SKILL.md + references):
     * the same compare-and-swap on the <em>primary</em> file as {@link #proposeChange} ({@code
     * baseBlobSha} null = it must not exist yet), then every file in {@code files} written (unchanged
     * content skipped) and every path in {@code deletePaths} removed — directly on the branch, or all
     * on one new branch behind a single pull request for a protected environment.
     */
    public WriteResult proposeFiles(FilesChangeCommand command) {
        GitRef target = command.primary();
        GitProviderPort port = providerRegistry.forProvider(target.provider());
        GitRepoRef repo = new GitRepoRef(target.repoOwner(), target.repoName());

        Optional<GitFileContent> current = port.getFileContent(repo, target.path(), target.branch());
        String currentContentSha = current.map(GitFileContent::contentSha).orElse(null);
        if (!Objects.equals(currentContentSha, command.baseBlobSha())) {
            return new StaleBaseResult(currentContentSha, command.baseBlobSha());
        }
        String commitMessage = CorrelationTrailer.append(command.commitMessage(), command.correlationId());

        String branch = target.branch();
        if (command.protectedEnvironment()) {
            branch = "sync/" + shortId(command.correlationId());
            port.createBranch(repo, branch, target.branch());
        }
        String lastCommit = null;
        String primaryBlob = null;
        for (Map.Entry<String, String> file : command.files().entrySet()) {
            Optional<GitFileContent> existing = port.getFileContent(repo, file.getKey(), branch);
            if (existing.isPresent() && Objects.equals(existing.get().content(), file.getValue())) {
                if (file.getKey().equals(target.path())) {
                    primaryBlob = existing.get().contentSha();
                }
                continue;
            }
            String base = existing.map(GitFileContent::contentSha).orElse(null);
            if (command.protectedEnvironment()) {
                lastCommit = port.commitFileToBranch(repo, branch, file.getKey(), file.getValue(), base, commitMessage).commitSha();
            } else {
                GitCommitResult result = port.writeFileDirect(repo, file.getKey(), branch, file.getValue(), base, commitMessage);
                lastCommit = result.commitSha();
                if (file.getKey().equals(target.path())) {
                    primaryBlob = result.contentSha();
                }
            }
        }
        for (String path : command.deletePaths()) {
            Optional<GitFileContent> existing = port.getFileContent(repo, path, branch);
            if (existing.isPresent()) {
                lastCommit = port.deleteFile(repo, path, branch, existing.get().contentSha(), commitMessage).commitSha();
            }
        }
        if (command.protectedEnvironment()) {
            GitChangeRequestRef changeRequest = port.openChangeRequest(
                    repo, branch, target.branch(), "platform-sync: update " + target.path(), commitMessage);
            return new PullRequestResult(Integer.parseInt(changeRequest.id()), changeRequest.url(), branch);
        }
        return new DirectCommitResult(lastCommit, primaryBlob);
    }

    /**
     * {@link #proposeFiles}'s input: {@code primary} targets the primary file (its path is the
     * compare-and-swap anchor); {@code files} is every path → content to write (primary included,
     * written first when listed first); {@code deletePaths} are removed.
     */
    public record FilesChangeCommand(
            GitRef primary,
            Map<String, String> files,
            Set<String> deletePaths,
            String baseBlobSha,
            boolean protectedEnvironment,
            String commitMessage,
            UUID correlationId
    ) {
    }

    private static String shortId(UUID correlationId) {
        return correlationId.toString().substring(0, 8);
    }

    public record ProposeChangeCommand(
            GitRef target,
            String yamlContent,
            String baseBlobSha,
            boolean protectedEnvironment,
            String commitMessage,
            UUID correlationId
    ) {
    }

    /** See {@link #deleteFile}'s javadoc for the {@code baseBlobSha}-optional semantics specific to delete. */
    public record DeleteChangeCommand(
            GitRef target,
            String baseBlobSha,
            boolean protectedEnvironment,
            String commitMessage,
            UUID correlationId
    ) {
    }

    public sealed interface WriteResult permits DirectCommitResult, PullRequestResult, StaleBaseResult {
    }

    public record DirectCommitResult(String newCommitSha, String newBlobSha) implements WriteResult {
    }

    public record PullRequestResult(int prNumber, String prUrl, String branchName) implements WriteResult {
    }

    public record StaleBaseResult(String currentBlobSha, String yourBaseSha) implements WriteResult {
    }
}
