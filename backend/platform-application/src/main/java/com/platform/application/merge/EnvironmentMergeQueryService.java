package com.platform.application.merge;

import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.githubsync.merge.EnvironmentMergeService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.application.audit.AuditService;
import com.platform.application.gitwrite.GitConfigurationGuard;
import com.platform.application.merge.gitless.GitlessDiffResult;
import com.platform.application.merge.gitless.GitlessDiffService;
import com.platform.application.merge.gitless.GitlessMergeService;
import com.platform.application.merge.gitless.GitlessPreviewMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.sync.git.GitRepoRef;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Wires {@link EnvironmentMergeService} (platform-github-sync's git-level merge engine) up to
 * {@code environmentId} pairs: resolves each side to a {@link GitRef} via the same
 * environment -&gt; project join {@link com.platform.application.gitprovider.EnvironmentLookupImpl} uses,
 * then delegates the actual preview/merge work to the engine.
 *
 * <p>{@link EnvironmentMergeService#mergePreview} and {@link EnvironmentMergeService#merge}
 * already return clean, wire-friendly types ({@code MergePreview} is a flat record; {@code
 * MergeOutcome} is a sealed interface of three small records) — this service maps them onto
 * {@link MergePreviewResult}/{@link MergeExecutionResult} rather than passing the
 * platform-github-sync types through as-is: platform-api (the only consumer) deliberately never
 * depends on platform-github-sync directly (see that module's {@code build.gradle.kts}), so those
 * types aren't visible on its compile classpath.
 */
@Service
public class EnvironmentMergeQueryService {

    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final EnvironmentMergeService environmentMergeService;
    private final GitlessDiffService gitlessDiffService;
    private final GitlessMergeService gitlessMergeService;
    private final AuditService auditService;
    /** Optional: field-level entries for git previews. */
    private final ObjectProvider<BranchPreviewDiff> branchPreviewDiff;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public EnvironmentMergeQueryService(
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            EnvironmentMergeService environmentMergeService,
            GitlessDiffService gitlessDiffService,
            GitlessMergeService gitlessMergeService,
            AuditService auditService,
            ObjectProvider<BranchPreviewDiff> branchPreviewDiff) {
        this.branchPreviewDiff = branchPreviewDiff;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.environmentMergeService = environmentMergeService;
        this.gitlessDiffService = gitlessDiffService;
        this.gitlessMergeService = gitlessMergeService;
        this.auditService = auditService;
    }

    public MergePreviewResult previewMerge(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        if (bothGitless(sourceEnvironmentId, targetEnvironmentId)) {
            return previewGitlessMerge(sourceEnvironmentId, targetEnvironmentId);
        }
        requireNeitherGitless(sourceEnvironmentId, targetEnvironmentId);
        requireGitBackedProject(sourceEnvironmentId);
        requireGitBackedProject(targetEnvironmentId);
        GitRef source = buildGitRef(sourceEnvironmentId);
        GitRef target = buildGitRef(targetEnvironmentId);
        EnvironmentMergeService.MergePreview preview = environmentMergeService.mergePreview(source, target);
        return new MergePreviewResult(
                preview.aheadBy(), preview.behindBy(), preview.diverged(), preview.autoMergeable(), preview.changedFiles(),
                branchEntries(source, target, preview.changedFiles()));
    }

    /**
     * Field-level detail of a git preview (the same document model and preview entries as gitless).
     * Best effort: the file-level preview stands on its own when the host can't be read file by file.
     */
    private List<MergePreviewEntry> branchEntries(GitRef source, GitRef target, List<String> changedFiles) {
        BranchPreviewDiff previewDiff = branchPreviewDiff.getIfAvailable();
        if (previewDiff == null) {
            return null;
        }
        try {
            return previewDiff.entries(source.provider(), new GitRepoRef(source.repoOwner(), source.repoName()),
                    source.branch(), target.branch(), changedFiles);
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(EnvironmentMergeQueryService.class)
                    .warn("Field-level git preview unavailable for {} -> {}: {}", source.branch(), target.branch(), e.getMessage());
            return null;
        }
    }

    public MergeExecutionResult executeMerge(
            UUID sourceEnvironmentId, UUID targetEnvironmentId, boolean viaPullRequest, String actorPrincipal) {
        if (bothGitless(sourceEnvironmentId, targetEnvironmentId)) {
            if (viaPullRequest) {
                throw new IllegalArgumentException(
                        "Gitless environments have no pull-request concept — merge directly instead.");
            }
            return executeGitlessMerge(sourceEnvironmentId, targetEnvironmentId, actorPrincipal);
        }
        requireNeitherGitless(sourceEnvironmentId, targetEnvironmentId);
        requireGitBackedProject(sourceEnvironmentId);
        requireGitBackedProject(targetEnvironmentId);
        GitRef source = buildGitRef(sourceEnvironmentId);
        GitRef target = buildGitRef(targetEnvironmentId);
        EnvironmentEntity targetEnvironment = requireEnvironment(targetEnvironmentId);
        ProjectEntity targetProject = requireProject(targetEnvironment.getProjectId());

        EnvironmentMergeService.MergeOutcome outcome =
                environmentMergeService.merge(source, target, viaPullRequest);

        MergeExecutionResult result = switch (outcome) {
            case EnvironmentMergeService.MergeSucceeded succeeded ->
                    new MergeExecutionResult.Succeeded(succeeded.mergeCommitSha());
            case EnvironmentMergeService.MergeConflict conflict ->
                    new MergeExecutionResult.Conflict(conflict.conflictingFiles());
            case EnvironmentMergeService.MergeViaPullRequest pullRequest ->
                    new MergeExecutionResult.PullRequestCreated(pullRequest.prNumber(), pullRequest.prUrl());
        };

        String mergeCommitSha = result instanceof MergeExecutionResult.Succeeded succeeded
                ? succeeded.mergeCommitSha()
                : null;

        auditService.record(
                ActorType.USER,
                actorPrincipal,
                "MERGE",
                "ENVIRONMENT",
                targetEnvironmentId,
                null,
                null,
                mergeCommitSha,
                null,
                targetProject.getOrganizationId(),
                targetProject.getId(),
                targetEnvironmentId);

        return result;
    }

    /**
     * The gitless counterpart of {@link #previewMerge}/{@link #executeMerge}'s git path — see
     * {@link GitlessDiffService}/{@link GitlessMergeService}'s javadocs for the full 3-way
     * diff/merge design. Mapped onto the SAME {@link MergePreviewResult}/{@link
     * MergeExecutionResult} wire shapes the git path already returns, so the existing frontend
     * merge view/conflicts panel render this with no shape changes. {@code aheadBy}/{@code behindBy}/
     * {@code diverged} have git's meaning, counted in definitions instead of commits: definitions the
     * source / the target changed since the merge base, and both non-zero
     * ({@link GitlessDiffService.Divergence}); {@code autoMergeable} is exact (no unresolved
     * conflict), unlike the git path's estimate. {@code entries} is the per-field detail of what the merge does
     * ({@link GitlessPreviewMapper}), {@code changedFiles}/{@code conflictingFiles} are
     * {@code "<type>/<slug> (<ACTION>)"} labels (see {@link GitlessDiffService#describe}) standing
     * in for file paths, and a successful merge's {@code mergeCommitSha} is a synthetic
     * {@code "gitless:<uuid>"} marker (there is no real commit) — the frontend recognizes this
     * prefix to render gitless-appropriate copy instead of a (nonexistent) commit link.
     */
    private MergePreviewResult previewGitlessMerge(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        // Stored conflict resolutions are already applied here (a resolved conflict previews as the
        // change it will make), and the current conflicts are recorded for the conflicts view.
        GitlessMergeService.GitlessPreview preview = gitlessMergeService.preview(sourceEnvironmentId, targetEnvironmentId);
        GitlessDiffResult diff = preview.diff();
        List<String> changedFiles = diff.entries().stream().map(GitlessDiffService::describe).toList();
        boolean hasConflicts = diff.hasConflicts();
        return new MergePreviewResult(preview.aheadBy(), preview.behindBy(), preview.diverged(), !hasConflicts, changedFiles,
                GitlessPreviewMapper.entries(diff, preview.appliedResolutions()));
    }

    /**
     * One environment this one can be merged with (the merge page defaulted to the project's
     * default environment and offered every environment, though a gitless merge only works between
     * an environment and its direct fork parent or child).
     *
     * @param relation {@code PARENT} (this environment was forked from it — the natural default),
     *                 {@code CHILD} (forked from this one), or {@code BRANCH} (git-backed: any other
     *                 environment of the project can be compared)
     */
    public record MergeTarget(UUID environmentId, String relation) {
    }

    public List<MergeTarget> mergeTargets(UUID environmentId) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        if (!isGitless(environmentId)) {
            return environmentRepository.findByProjectId(environment.getProjectId()).stream()
                    .filter(e -> !e.getId().equals(environmentId))
                    .map(e -> new MergeTarget(e.getId(), "BRANCH"))
                    .toList();
        }
        return gitlessDiffService.forkRelatives(environmentId).entrySet().stream()
                .map(entry -> new MergeTarget(entry.getKey(), entry.getValue()))
                .toList();
    }

    private MergeExecutionResult executeGitlessMerge(UUID sourceEnvironmentId, UUID targetEnvironmentId, String actorPrincipal) {
        EnvironmentEntity targetEnvironment = requireEnvironment(targetEnvironmentId);
        ProjectEntity targetProject = requireProject(targetEnvironment.getProjectId());

        GitlessMergeService.GitlessMergeOutcome outcome = gitlessMergeService.merge(sourceEnvironmentId, targetEnvironmentId);
        MergeExecutionResult result = switch (outcome) {
            case GitlessMergeService.GitlessMergeSucceeded ignored ->
                    new MergeExecutionResult.Succeeded("gitless:" + UUID.randomUUID());
            case GitlessMergeService.GitlessMergeConflict conflict ->
                    new MergeExecutionResult.Conflict(conflict.conflictingEntities());
        };

        String mergeMarker = result instanceof MergeExecutionResult.Succeeded succeeded ? succeeded.mergeCommitSha() : null;
        // One correlation id ties the merge row to every relation-change row it produced.
        UUID correlationId = UUID.randomUUID();

        auditService.record(
                ActorType.USER,
                actorPrincipal,
                "MERGE",
                "ENVIRONMENT",
                targetEnvironmentId,
                null,
                null,
                mergeMarker,
                correlationId,
                targetProject.getOrganizationId(),
                targetProject.getId(),
                targetEnvironmentId);

        if (outcome instanceof GitlessMergeService.GitlessMergeSucceeded succeeded) {
            // Every relation change a merge applies (grant, KB link, subagent edge, KB
            // source) gets its own audit row — a merge used to change them with only the single
            // ENVIRONMENT MERGE row to show for it.
            for (GitlessMergeService.RelationChange change : succeeded.relationChanges()) {
                ObjectNode before = objectMapper.createObjectNode();
                before.set("entries", objectMapper.valueToTree(change.before()));
                ObjectNode after = objectMapper.createObjectNode();
                after.set("entries", objectMapper.valueToTree(change.after()));
                after.put("ownerSlug", change.ownerSlug());
                after.put("mergedFromEnvironmentId", sourceEnvironmentId.toString());
                if (!change.unapplied().isEmpty()) {
                    after.set("unapplied", objectMapper.valueToTree(change.unapplied()));
                }
                auditService.record(
                        ActorType.USER,
                        actorPrincipal,
                        "MERGE_APPLY",
                        change.auditEntityType(),
                        change.ownerId(),
                        before,
                        after,
                        mergeMarker,
                        correlationId,
                        targetProject.getOrganizationId(),
                        targetProject.getId(),
                        targetEnvironmentId);
            }
        }

        return result;
    }

    private boolean bothGitless(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        return isGitless(sourceEnvironmentId) && isGitless(targetEnvironmentId);
    }

    /**
     * @throws IllegalArgumentException if exactly one of the two environments is gitless — a mixed
     *                                   pair this engine (deliberately) doesn't support; the
     *                                   all-gitless and all-git-backed cases are each handled by
     *                                   their own path instead.
     */
    private void requireNeitherGitless(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        if (isGitless(sourceEnvironmentId) || isGitless(targetEnvironmentId)) {
            throw new IllegalArgumentException(
                    "Merge is only supported between two git-backed environments or two gitless "
                            + "environments today — not a mix of both.");
        }
    }

    private boolean isGitless(UUID environmentId) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        ProjectEntity project = requireProject(environment.getProjectId());
        return !GitConfigurationGuard.isGitConfigured(project);
    }

    /**
     * {@link EnvironmentMergeService#mergePreview} and its pull-request-based {@link
     * EnvironmentMergeService#merge} path are now provider-neutral (via {@code GitProviderPort}),
     * so this guard is relaxed to any project with a real git repo connected — GitHub or Gitea —
     * rather than GitHub specifically. GitLab stays excluded here (its adapter has never been
     * live-verified against a real GitLab instance — see {@code platform-gitlab-sync/CLAUDE.md});
     * the GitHub-only atomic no-pull-request merge mode is separately gated inside {@link
     * EnvironmentMergeService#merge} itself, not by this all-or-nothing project-level guard.
     *
     * <p>{@link com.platform.application.sync.SyncConflictService#detail} now applies this
     * exact same GitHub-or-Gitea provider set via its own guard (a separate, independently-resolved
     * {@code GitProviderPort}, since it enriches conflict sides rather than previewing/merging a
     * branch) — the two guards are intentionally kept as separate code paths rather than factored
     * into one shared helper, since they live in different services with different constructors.
     */
    private void requireGitBackedProject(UUID environmentId) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        ProjectEntity project = requireProject(environment.getProjectId());
        boolean supportedProvider = project.getGitProvider() == GitProvider.GITHUB
                || project.getGitProvider() == GitProvider.GITEA;
        if (!supportedProvider || project.getGithubRepoOwner() == null || project.getGithubRepoName() == null) {
            throw new IllegalArgumentException(
                    "Merge is only supported for GitHub- or Gitea-backed projects today");
        }
    }

    private GitRef buildGitRef(UUID environmentId) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        ProjectEntity project = requireProject(environment.getProjectId());
        return new GitRef(
                project.getGitProvider(),
                project.getGithubRepoOwner(),
                project.getGithubRepoName(),
                environment.getBranchName(),
                null,
                environment.getHeadCommitSha());
    }

    private EnvironmentEntity requireEnvironment(UUID environmentId) {
        return environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("No environment " + environmentId));
    }

    private ProjectEntity requireProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("No project " + projectId));
    }
}
