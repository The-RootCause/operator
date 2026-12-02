package com.platform.application.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.definition.DefinitionTypeRegistry;
import com.platform.application.merge.gitless.GitlessConflictService;
import com.platform.persistence.jpa.entity.SyncConflictKind;
import com.platform.domain.GitProvider;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.SyncConflictEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.SyncConflictRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;

/**
 * Read/write over {@code sync_conflicts}: git sync conflicts (thin pass-through, resolution is a
 * recorded label) and gitless merge conflicts (field-level detail and a resolution that the
 * next merge really applies, see {@link GitlessConflictService}).
 */
@Service
public class SyncConflictService {

    private static final String STATUS_OPEN = "OPEN";
    private static final String STATUS_RESOLVED = "RESOLVED";

    private final SyncConflictRepository syncConflictRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final DefinitionTypeRegistry definitionTypes;
    private final GitProviderRegistry gitProviderRegistry;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final GitlessConflictService gitlessConflictService;

    public SyncConflictService(
            SyncConflictRepository syncConflictRepository, EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository, DefinitionTypeRegistry definitionTypes,
            GitProviderRegistry gitProviderRegistry, AuditService auditService, ObjectMapper objectMapper,
            GitlessConflictService gitlessConflictService) {
        this.syncConflictRepository = syncConflictRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.definitionTypes = definitionTypes;
        this.gitProviderRegistry = gitProviderRegistry;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.gitlessConflictService = gitlessConflictService;
    }


    /** {@code audit_log.organization_id} is NOT NULL; resolves it (and projectId) from the environment. Returns {@code [orgId, projectId]}, both null if unresolvable. */
    private UUID[] resolveOrgAndProject(UUID environmentId) {
        if (environmentId == null) {
            return new UUID[] {null, null};
        }
        return environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .flatMap(projectRepository::findById)
                .map(project -> new UUID[] {project.getOrganizationId(), project.getId()})
                .orElse(new UUID[] {null, null});
    }

    /**
     * @param targetEnvironmentId gitless merge conflicts only: the merge target
     * @param gitless             gitless merge conflicts only (else null): {@code {sourceEnvironmentId,
     *                            targetEnvironmentId, entityType, slug, conflictKind (FIELDS | ADD_ADD |
     *                            SOURCE_DELETED | TARGET_DELETED), keepSourceAllowed, fields: [{path,
     *                            field, key, base, source, target, customAllowed}], baseContent,
     *                            sourceContent, targetContent, resolution}} — see
     *                            {@link GitlessConflictService}
     */
    public record ConflictSummary(
            UUID id,
            String entityType,
            UUID entityId,
            String kind,
            String baseSha,
            String oursSha,
            String theirsSha,
            String status,
            UUID targetEnvironmentId,
            JsonNode gitless,
            /** The environment whose merge produced the conflict (the merge source). */
            UUID sourceEnvironmentId,
            /**
             * Relative to the environment the list was asked for: {@code OUTGOING} = merging it
             * into {@code targetEnvironmentId}, {@code INCOMING} = {@code sourceEnvironmentId} merging
             * into it. Null for git sync conflicts (single-environment).
             */
            String direction) {
    }

    /**
     * Open conflicts of {@code environmentId}, plus its RESOLVED gitless merge conflicts that the
     * next merge will apply (so the merge page can show "resolved n of m" and let a resolution be
     * changed). Resolved git sync conflicts are history and stay out, as before.
     */
    public List<ConflictSummary> listOpen(UUID environmentId) {
        List<ConflictSummary> out = new ArrayList<>(
                syncConflictRepository.findByEnvironmentIdAndStatusIn(environmentId, List.of(STATUS_OPEN, STATUS_RESOLVED)).stream()
                        .filter(c -> STATUS_OPEN.equals(c.getStatus()) || c.getKind() == SyncConflictKind.GITLESS_MERGE_CONFLICT)
                        .map(c -> toSummary(c, environmentId))
                        .toList());
        // A gitless merge conflict is stored on its SOURCE environment, so the target's list
        // used to be empty although the conflict blocks merging into it. List it from both sides.
        syncConflictRepository.findByTargetEnvironmentIdAndStatusIn(environmentId, List.of(STATUS_OPEN, STATUS_RESOLVED)).stream()
                .filter(c -> c.getKind() == SyncConflictKind.GITLESS_MERGE_CONFLICT)
                .filter(c -> !environmentId.equals(c.getEnvironmentId()))
                .map(c -> toSummary(c, environmentId))
                .forEach(out::add);
        return out;
    }

    /**
     * One conflict side's git-backed content and, best-effort, the commit that produced it.
     * {@code sha} is a git BLOB sha (of the one entity file), not a commit sha — see
     * {@code ConflictNotification}'s own doc comment — so {@code commitMessage}/{@code authorName}/
     * {@code committedAt} come from a bounded history search ({@link
     * GitProviderPort#findCommitForBlob}, resolved per-project via {@link GitProviderRegistry}), not
     * a direct lookup. Every field past {@code sha} is nullable and MUST be rendered as a
     * "—"-style empty state, never treated as an error: a {@code null} {@code sha} means this side
     * has no real git object at all (e.g. the abandoned edit on a {@code STALE_BASE} conflict's
     * "ours" side, which never got committed), a non-null {@code sha} with {@code null}
     * content/commit fields means the object exists but this system couldn't cheaply resolve it
     * (blob evicted, commit older than the lookback window, repo not GitHub/Gitea, or a genuine
     * provider API failure — see {@link #resolveSide}) — a real, expected outcome, not a bug.
     */
    public record ConflictSide(String sha, String content, String commitMessage, String authorName, Instant committedAt) {

        private static final ConflictSide EMPTY = new ConflictSide(null, null, null, null, null);
    }

    public record ConflictDetail(UUID id, String entityType, UUID entityId, String kind,
                                  ConflictSide base, ConflictSide ours, ConflictSide theirs) {
    }

    /**
     * Enriches a conflict's three bare blob shas with real file content and (best-effort) commit
     * metadata, resolved through {@link GitProviderRegistry}/{@link GitProviderPort} — provider-
     * neutral for GitHub or Gitea, the same pair {@code EnvironmentMergeQueryService.requireGitBackedProject}
     * accepts (GitLab stays excluded: its adapter has never been live-verified against a real
     * GitLab instance). A project on an unsupported provider, or one with no repo linked yet,
     * degrades to sha-only sides rather than throwing — same as before this was made
     * provider-agnostic.
     */
    public ConflictDetail detail(UUID conflictId) {
        SyncConflictEntity entity = syncConflictRepository.findById(conflictId)
                .orElseThrow(() -> new NoSuchElementException("No sync conflict " + conflictId));

        if (entity.getKind() == SyncConflictKind.GITLESS_MERGE_CONFLICT) {
            // No git objects: each side is the entity's content (ours = the merge source, theirs =
            // the target), sha = its canonical content hash.
            JsonNode details = entity.getDetails();
            return new ConflictDetail(entity.getId(), entity.getEntityType(), entity.getEntityId(), entity.getKind().name(),
                    contentSide(entity.getBaseSha(), details == null ? null : details.get("baseContent")),
                    contentSide(entity.getOursSha(), details == null ? null : details.get("sourceContent")),
                    contentSide(entity.getTheirsSha(), details == null ? null : details.get("targetContent")));
        }

        EnvironmentEntity environment = environmentRepository.findById(entity.getEnvironmentId()).orElse(null);
        ProjectEntity project = environment != null
                ? projectRepository.findById(environment.getProjectId()).orElse(null)
                : null;

        boolean supportedProvider = project != null
                && (project.getGitProvider() == GitProvider.GITHUB || project.getGitProvider() == GitProvider.GITEA);

        if (project == null || environment == null || !supportedProvider
                || project.getGithubRepoOwner() == null || project.getGithubRepoName() == null) {
            return new ConflictDetail(entity.getId(), entity.getEntityType(), entity.getEntityId(),
                    entity.getKind().name(),
                    shaOnly(entity.getBaseSha()), shaOnly(entity.getOursSha()), shaOnly(entity.getTheirsSha()));
        }

        GitProviderPort port = gitProviderRegistry.forProvider(project.getGitProvider());
        GitRepoRef repo = new GitRepoRef(project.getGithubRepoOwner(), project.getGithubRepoName());
        String filePath = resolveFilePath(entity.getEntityType(), entity.getEntityId());

        return new ConflictDetail(entity.getId(), entity.getEntityType(), entity.getEntityId(), entity.getKind().name(),
                resolveSide(port, repo, environment.getBranchName(), filePath, entity.getBaseSha()),
                resolveSide(port, repo, environment.getBranchName(), filePath, entity.getOursSha()),
                resolveSide(port, repo, environment.getBranchName(), filePath, entity.getTheirsSha()));
    }

    /**
     * Calls into {@link GitProviderPort#getBlobContent}/{@link GitProviderPort#findCommitForBlob}
     * for one conflict side, swallowing a genuine {@link GitProviderException} into the same
     * "couldn't cheaply resolve it" null-fields outcome {@link ConflictSide}'s own javadoc already
     * documents as expected — this method must never throw, by that same contract.
     */
    private ConflictSide resolveSide(GitProviderPort port, GitRepoRef repo, String branch, String filePath, String sha) {
        if (sha == null || sha.isBlank()) {
            return ConflictSide.EMPTY;
        }
        String content = tryGetBlobContent(port, repo, sha);
        GitProviderPort.GitCommitInfo commitInfo = filePath == null ? null
                : tryFindCommitForBlob(port, repo, branch, filePath, sha);
        return new ConflictSide(sha, content,
                commitInfo != null ? commitInfo.message() : null,
                commitInfo != null ? commitInfo.authorName() : null,
                commitInfo != null ? commitInfo.committedAt() : null);
    }

    private static String tryGetBlobContent(GitProviderPort port, GitRepoRef repo, String sha) {
        try {
            return port.getBlobContent(repo, sha).orElse(null);
        } catch (GitProviderException e) {
            return null;
        }
    }

    private static GitProviderPort.GitCommitInfo tryFindCommitForBlob(
            GitProviderPort port, GitRepoRef repo, String branch, String filePath, String sha) {
        try {
            return port.findCommitForBlob(repo, branch, filePath, sha).orElse(null);
        } catch (GitProviderException e) {
            return null;
        }
    }

    private ConflictSide contentSide(String sha, JsonNode content) {
        String text = gitlessConflictService.prettyContent(content);
        return sha == null && text == null ? ConflictSide.EMPTY : new ConflictSide(sha, text, null, null, null);
    }

    private static ConflictSide shaOnly(String sha) {
        return (sha == null || sha.isBlank()) ? ConflictSide.EMPTY : new ConflictSide(sha, null, null, null, null);
    }

    /**
     * Looks up the entity's current file path by {@code (entityType, entityId)} — see
     * {@code DefinitionWriteService}'s callers (the per-type definition writers) for the exact {@code entityType} string
     * convention (the definition registry's keys: {@code "agent"}/{@code "tool"}/{@code "knowledgeBase"}/…).
     * Returns {@code null} for a {@code SEMANTIC_CONFLICT}'s synthetic name-based entity id (never
     * a real row — see {@code SemanticDiffService.entityIdFrom}'s doc comment) or any other
     * unresolvable id, which just means the commit-history search above is skipped for this side.
     */
    private String resolveFilePath(String entityType, UUID entityId) {
        return definitionTypes.forKey(entityType).flatMap(type -> type.filePathOf(entityId)).orElse(null);
    }

    public ConflictSummary resolve(UUID conflictId, String resolutionStrategy, String resolvedByPrincipal) {
        return resolve(conflictId, resolutionStrategy, List.of(), resolvedByPrincipal);
    }

    /**
     * @param fieldChoices gitless merge conflicts with strategy {@code fields} only: a choice per
     *                     conflicting path (see {@link GitlessConflictService#resolve})
     */
    public ConflictSummary resolve(UUID conflictId, String resolutionStrategy, List<GitlessConflictService.FieldChoice> fieldChoices,
                                   String resolvedByPrincipal) {
        SyncConflictEntity entity = syncConflictRepository.findById(conflictId)
                .orElseThrow(() -> new NoSuchElementException("No sync conflict " + conflictId));
        SyncConflictEntity saved;
        if (entity.getKind() == SyncConflictKind.GITLESS_MERGE_CONFLICT) {
            saved = gitlessConflictService.resolve(entity, resolutionStrategy, fieldChoices, resolvedByPrincipal);
        } else {
            entity.setStatus(STATUS_RESOLVED);
            entity.setResolutionStrategy(resolutionStrategy);
            entity.setResolvedBy(resolvedByPrincipal);
            entity.setResolvedAt(Instant.now());
            saved = syncConflictRepository.save(entity);
        }
        ConflictSummary summary = toSummary(saved, saved.getEnvironmentId());
        UUID[] orgAndProject = resolveOrgAndProject(entity.getEnvironmentId());
        auditService.record(ActorType.USER, resolvedByPrincipal, "RESOLVE", "SyncConflict", conflictId,
                null, objectMapper.valueToTree(summary), null, null,
                orgAndProject[0], orgAndProject[1], entity.getEnvironmentId());
        return summary;
    }

    static ConflictSummary toSummary(SyncConflictEntity entity, UUID viewingEnvironmentId) {
        boolean gitless = entity.getKind() == SyncConflictKind.GITLESS_MERGE_CONFLICT;
        String direction = !gitless ? null
                : Objects.equals(entity.getTargetEnvironmentId(), viewingEnvironmentId)
                        && !Objects.equals(entity.getEnvironmentId(), viewingEnvironmentId)
                        ? "INCOMING" : "OUTGOING";
        return new ConflictSummary(
                entity.getId(),
                entity.getEntityType(),
                entity.getEntityId(),
                entity.getKind().name(),
                entity.getBaseSha(),
                entity.getOursSha(),
                entity.getTheirsSha(),
                entity.getStatus(),
                entity.getTargetEnvironmentId(),
                gitless ? entity.getDetails() : null,
                entity.getEnvironmentId(),
                direction);
    }
}
