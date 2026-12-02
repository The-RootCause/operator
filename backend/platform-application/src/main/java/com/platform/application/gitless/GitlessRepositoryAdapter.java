package com.platform.application.gitless;

import com.platform.application.gitwrite.GitRefs;
import com.platform.application.merge.gitless.GitlessDiffService;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.EnvironmentDocumentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.EnvironmentDocumentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitRepoRef;
import com.platform.sync.parsing.GitBlobShaCalculator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The gitless virtual repository behind {@link GitProviderPort} ({@link GitProvider#GITLESS}): a
 * project without a git host stores each environment's definition files in
 * {@code environment_documents}, and every definition read/write ({@code GitWriteService}, sync,
 * resync, fork) reaches them through the same port as a real git host (docs/gitless.md).
 *
 * <ul>
 *   <li>repository = {@code gitless/<projectId>} ({@link GitRefs#repo}); branch = the environment's
 *       branch name;</li>
 *   <li>a file's sha is its git blob sha, and a write is an atomic compare-and-swap on it;</li>
 *   <li>a "commit" sha is the branch head: a digest of every {@code path:blob} of the
 *       environment, so it changes with every write;</li>
 *   <li>{@link #createBranch} copies every file of the source environment into the target one
 *       (which must exist already); there are no pull requests.</li>
 * </ul>
 */
@Component
public class GitlessRepositoryAdapter implements GitProviderPort {

    private final EnvironmentDocumentRepository documents;
    private final EnvironmentRepository environments;
    /** Lazily resolved: the merge engine depends on this adapter through {@link GitlessRepositoryService}. */
    private final ObjectProvider<GitlessDiffService> diffService;

    public GitlessRepositoryAdapter(EnvironmentDocumentRepository documents, EnvironmentRepository environments,
                                    ObjectProvider<GitlessDiffService> diffService) {
        this.documents = documents;
        this.environments = environments;
        this.diffService = diffService;
    }

    @Override
    public GitProvider provider() {
        return GitProvider.GITLESS;
    }

    /** The environment a (repository, branch) pair names, if any. */
    public Optional<UUID> environmentId(GitRepoRef repo, String branch) {
        if (repo == null || !GitRefs.GITLESS_OWNER.equals(repo.owner()) || branch == null) {
            return Optional.empty();
        }
        UUID projectId;
        try {
            projectId = UUID.fromString(repo.name());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return environments.findByProjectIdAndBranchName(projectId, branch).map(EnvironmentEntity::getId);
    }

    private UUID requireEnvironment(GitRepoRef repo, String branch) {
        return environmentId(repo, branch).orElseThrow(() ->
                new GitProviderException("No gitless environment " + branch + " in " + repo.name()));
    }

    @Override
    public Optional<GitFileContent> getFileContent(GitRepoRef repo, String path, String branch) {
        return environmentId(repo, branch)
                .flatMap(env -> documents.findByEnvironmentIdAndPath(env, path))
                .map(doc -> new GitFileContent(doc.getContent(), doc.getBlobSha()));
    }

    @Override
    public List<String> listTrackedFiles(GitRepoRef repo, String branch) {
        return environmentId(repo, branch)
                .map(env -> documents.findByEnvironmentIdOrderByPath(env).stream().map(EnvironmentDocumentEntity::getPath).toList())
                .orElse(List.of());
    }

    @Override
    public Optional<String> branchHeadCommitSha(GitRepoRef repo, String branch) {
        return environmentId(repo, branch).map(this::head);
    }

    /** The environment's head: sha-1 over its sorted {@code path:blob} lines. */
    public String head(UUID environmentId) {
        StringBuilder lines = new StringBuilder();
        for (EnvironmentDocumentEntity doc : documents.findByEnvironmentIdOrderByPath(environmentId)) {
            lines.append(doc.getPath()).append(':').append(doc.getBlobSha()).append('\n');
        }
        return GitBlobShaCalculator.compute(lines.toString());
    }

    @Override
    @Transactional
    public GitCommitResult writeFileDirect(GitRepoRef repo, String path, String branch, String content, String baseContentSha,
                                           String commitMessage) {
        UUID env = requireEnvironment(repo, branch);
        String blob = write(env, path, content, baseContentSha);
        return new GitCommitResult(head(env), blob);
    }

    /**
     * Writes one file with a compare-and-swap on its blob ({@code expectedBlobSha} null = must not
     * exist); returns the new blob sha.
     *
     * @throws GitProviderException when the file changed underneath (the caller's base is stale)
     */
    @Transactional
    public String write(UUID environmentId, String path, String content, String expectedBlobSha) {
        String blob = GitBlobShaCalculator.compute(content);
        Instant now = Instant.now();
        Optional<EnvironmentDocumentEntity> current = documents.findByEnvironmentIdAndPath(environmentId, path);
        if (expectedBlobSha == null) {
            if (current.isPresent()) {
                if (current.get().getBlobSha().equals(blob)) {
                    return blob;
                }
                throw new GitProviderException("File " + path + " already exists (stale base)");
            }
            documents.saveAndFlush(EnvironmentDocumentEntity.builder().environmentId(environmentId).path(path)
                    .content(content).blobSha(blob).updatedAt(now).build());
            return blob;
        }
        if (documents.compareAndSet(environmentId, path, expectedBlobSha, content, blob, now) == 0) {
            throw new GitProviderException("File " + path + " changed since " + expectedBlobSha + " (stale base)");
        }
        return blob;
    }

    /** Writes a file whatever its current content (fork copy, merge application). */
    @Transactional
    public String put(UUID environmentId, String path, String content) {
        String blob = GitBlobShaCalculator.compute(content);
        EnvironmentDocumentEntity doc = documents.findByEnvironmentIdAndPath(environmentId, path)
                .orElseGet(() -> EnvironmentDocumentEntity.builder().environmentId(environmentId).path(path).build());
        if (blob.equals(doc.getBlobSha())) {
            return blob;
        }
        doc.setContent(content);
        doc.setBlobSha(blob);
        doc.setUpdatedAt(Instant.now());
        documents.saveAndFlush(doc);
        return blob;
    }

    @Transactional
    public boolean remove(UUID environmentId, String path) {
        return documents.deleteByEnvironmentIdAndPath(environmentId, path) > 0;
    }

    /** Every file of an environment, path → content (sorted by path). */
    public Map<String, String> files(UUID environmentId) {
        Map<String, String> out = new LinkedHashMap<>();
        documents.findByEnvironmentIdOrderByPath(environmentId).forEach(doc -> out.put(doc.getPath(), doc.getContent()));
        return out;
    }

    /** Copies every file of {@code sourceEnvironmentId} into {@code targetEnvironmentId}; returns the new head. */
    @Transactional
    public String copy(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        files(sourceEnvironmentId).forEach((path, content) -> put(targetEnvironmentId, path, content));
        return head(targetEnvironmentId);
    }

    @Override
    @Transactional
    public String createBranch(GitRepoRef repo, String newBranch, String fromBranch) {
        return copy(requireEnvironment(repo, fromBranch), requireEnvironment(repo, newBranch));
    }

    @Override
    public GitCommitResult commitFileToBranch(GitRepoRef repo, String branch, String path, String content, String baseContentSha,
                                              String commitMessage) {
        throw new GitProviderException("Gitless environments have no pull requests: write the environment directly");
    }

    @Override
    public GitChangeRequestRef openChangeRequest(GitRepoRef repo, String sourceBranch, String targetBranch, String title,
                                                 String description) {
        throw new GitProviderException("Gitless environments have no pull requests: merge the environments instead");
    }

    @Override
    public GitCompareResult compareRefs(GitRepoRef repo, String base, String head) {
        Map<String, String> baseBlobs = blobs(requireEnvironment(repo, base));
        Map<String, String> headBlobs = blobs(requireEnvironment(repo, head));
        Set<String> changed = new TreeSet<>();
        Set<String> paths = new TreeSet<>(baseBlobs.keySet());
        paths.addAll(headBlobs.keySet());
        for (String path : paths) {
            if (!Objects.equals(baseBlobs.get(path), headBlobs.get(path))) {
                changed.add(path);
            }
        }
        GitlessDiffService diffs = diffService.getIfAvailable();
        if (diffs == null) {
            // No merge engine wired (plain unit construction): every differing file counts on both sides.
            return new GitCompareResult(changed.size(), changed.size(), List.copyOf(changed));
        }
        // Ahead/behind with git's meaning (changes on head / on base since their merge base), counted in
        // definitions; this used to hardcode behindBy 0.
        GitlessDiffService.Divergence divergence = diffs.divergence(requireEnvironment(repo, head), requireEnvironment(repo, base));
        return new GitCompareResult(divergence.aheadBy(), divergence.behindBy(), List.copyOf(changed));
    }

    private Map<String, String> blobs(UUID environmentId) {
        Map<String, String> out = new HashMap<>();
        documents.findByEnvironmentIdOrderByPath(environmentId).forEach(doc -> out.put(doc.getPath(), doc.getBlobSha()));
        return out;
    }

    @Override
    @Transactional
    public GitCommitResult deleteFile(GitRepoRef repo, String path, String branch, String contentSha, String commitMessage) {
        UUID env = requireEnvironment(repo, branch);
        remove(env, path);
        return new GitCommitResult(head(env), null);
    }

    @Override
    public Optional<String> getBlobContent(GitRepoRef repo, String blobSha) {
        UUID projectId;
        try {
            projectId = UUID.fromString(repo.name());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        List<UUID> envIds = environments.findByProjectId(projectId).stream().map(EnvironmentEntity::getId).toList();
        return envIds.isEmpty() ? Optional.empty()
                : documents.findFirstByBlobShaAndEnvironmentIdIn(blobSha, envIds).map(EnvironmentDocumentEntity::getContent);
    }

    @Override
    public Optional<GitCommitInfo> findCommitForBlob(GitRepoRef repo, String branch, String path, String blobSha) {
        return Optional.empty();
    }
}
