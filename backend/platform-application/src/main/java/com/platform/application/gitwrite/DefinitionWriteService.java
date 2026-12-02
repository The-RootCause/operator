package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.ConflictKind;
import com.platform.sync.ConflictNotification;
import com.platform.sync.ConflictNotificationPort;
import com.platform.sync.write.GitWriteService;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The shared write path of every UI definition edit (agents, tools, knowledge bases, functions):
 * resolves where the environment's files live ({@link GitRefs}: the git host's branch, or the
 * gitless virtual repository — both a {@code GitProviderPort} behind {@link GitWriteService}), asks
 * the protected-environment gate ({@link GitRefs#protectedWrites}: a pull request for git, a
 * {@link ProtectedEnvironmentException} for gitless), runs the per-file compare-and-swap write or
 * delete, writes the {@code USER}-actor audit row, and maps the outcome onto a
 * {@link ChangeProposalResult} (direct commit, pull request, stale base).
 *
 * <p>It also owns the row bookkeeping every definition shares ({@link DefinitionRow}):
 * <ul>
 *   <li><b>A pull request never changes the served row</b>: only {@code sync_status=DIRTY} +
 *       {@code pending_pr_url} are recorded; the merge sync applies the content.</li>
 *   <li><b>Creates</b> insert a {@code DIRTY} placeholder row first (the database owns the generated
 *       id and the slug uniqueness), write the file with {@code baseBlobSha=null} ("must not exist
 *       yet"), and roll the row back on a stale base <em>or</em> a thrown exception (including the
 *       protected gitless refusal).</li>
 * </ul>
 */
@Service
public class DefinitionWriteService {

    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final GitWriteService gitWriteService;
    private final ConflictNotificationPort conflictNotificationPort;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public DefinitionWriteService(EnvironmentRepository environmentRepository, ProjectRepository projectRepository,
                                  GitWriteService gitWriteService, ConflictNotificationPort conflictNotificationPort,
                                  AuditService auditService, ObjectMapper objectMapper) {
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.gitWriteService = gitWriteService;
        this.conflictNotificationPort = conflictNotificationPort;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** The environment a write goes to, with its project (where its files live, who owns the audit row). */
    public record Target(EnvironmentEntity environment, ProjectEntity project) {

        public UUID environmentId() {
            return environment.getId();
        }

        public UUID projectId() {
            return project.getId();
        }

        GitRef ref(String path) {
            return GitRefs.of(project, environment, path);
        }

        boolean protectedWrites() {
            return GitRefs.protectedWrites(project, environment);
        }
    }

    public Target target(UUID environmentId) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        return new Target(environment, requireProject(environment.getProjectId()));
    }

    public EnvironmentEntity requireEnvironment(UUID environmentId) {
        return environmentRepository.findById(environmentId)
                .orElseThrow(() -> new IllegalArgumentException("Environment not found: " + environmentId));
    }

    private ProjectEntity requireProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found: " + projectId));
    }

    /** Whether the change landed (committed or proposed), as opposed to a stale base. */
    public static boolean written(ChangeProposalResult result) {
        return result instanceof ChangeProposalResult.DirectCommit || result instanceof ChangeProposalResult.PullRequest;
    }

    /** A definition's folder name derived from its display name (lowercase alnum + hyphens). */
    public static String slugify(String name) {
        String base = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        String slug = base.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return slug.isBlank() ? "untitled-" + UUID.randomUUID().toString().substring(0, 8) : slug;
    }

    /**
     * Writes {@code content} to {@code path} (compare-and-swap on {@code baseBlobSha}; {@code null}
     * = the file must not exist yet) and audits the outcome ({@code <entityType>.change.committed} /
     * {@code .change.proposed_pr}). A git stale base is reported to the conflict port; a gitless one
     * is not a sync conflict (no branch or file to reconcile): the editor reloads.
     */
    public ChangeProposalResult write(Target target, String path, String content, String baseBlobSha, String commitMessage,
                                      String actorPrincipalId, String entityType, UUID entityId, JsonNode before) {
        GitRef ref = target.ref(path);
        UUID correlationId = UUID.randomUUID();
        GitWriteService.WriteResult writeResult = gitWriteService.proposeChange(new GitWriteService.ProposeChangeCommand(
                ref, content, baseBlobSha, target.protectedWrites(), commitMessage, correlationId));

        return switch (writeResult) {
            case GitWriteService.DirectCommitResult direct -> {
                auditService.record(ActorType.USER, actorPrincipalId, entityType + ".change.committed", entityType,
                        entityId, before, objectMapper.valueToTree(Map.of("yaml", content)),
                        direct.newCommitSha(), correlationId, target.project().getOrganizationId(), target.projectId(),
                        target.environmentId());
                yield new ChangeProposalResult.DirectCommit(direct.newCommitSha(), direct.newBlobSha());
            }
            case GitWriteService.PullRequestResult pr -> {
                auditService.record(ActorType.USER, actorPrincipalId, entityType + ".change.proposed_pr", entityType,
                        entityId, before, objectMapper.valueToTree(Map.of("yaml", content, "prUrl", pr.prUrl())),
                        null, correlationId, target.project().getOrganizationId(), target.projectId(), target.environmentId());
                yield new ChangeProposalResult.PullRequest(pr.prNumber(), pr.prUrl(), pr.branchName());
            }
            case GitWriteService.StaleBaseResult stale -> {
                if (ref.provider() != GitProvider.GITLESS) {
                    notifyStaleBase(target, entityType, entityId, baseBlobSha, stale);
                }
                yield new ChangeProposalResult.StaleBase(stale.currentBlobSha(), stale.yourBaseSha());
            }
        };
    }

    /**
     * Writes a brand-new definition's file for its just-inserted placeholder row
     * ({@code baseBlobSha=null}) and settles the row: a stale base or a thrown exception (a failed
     * write, a protected gitless environment) deletes it; a pull request leaves it pending (there is
     * no served version to protect); a direct commit anchors it CLEAN.
     */
    ChangeProposalResult create(Target target, DefinitionRow placeholder, String path, String content, String commitMessage,
                                String actorPrincipalId, String entityType, UUID entityId) {
        ChangeProposalResult result = createFile(target, placeholder, path, content, commitMessage, actorPrincipalId,
                entityType, entityId);
        if (result instanceof ChangeProposalResult.PullRequest pr) {
            placeholder.markPending(pr.prUrl());
            placeholder.save().run();
        } else if (result instanceof ChangeProposalResult.DirectCommit direct) {
            placeholder.anchor(direct);
            placeholder.save().run();
        }
        return result;
    }

    /**
     * The rollback half of {@link #create}: writes the file and deletes the placeholder row on a
     * stale base or a thrown exception.
     */
    private ChangeProposalResult createFile(Target target, DefinitionRow placeholder, String path, String content, String commitMessage,
                                    String actorPrincipalId, String entityType, UUID entityId) {
        ChangeProposalResult result;
        try {
            result = write(target, path, content, null, commitMessage, actorPrincipalId, entityType, entityId, null);
        } catch (RuntimeException e) {
            placeholder.delete().run();
            throw e;
        }
        if (!written(result)) {
            placeholder.delete().run();
        }
        return result;
    }

    /**
     * Settles a change of an existing definition on its row: a direct commit applies the served
     * fields ({@code applyServed}), anchors the row and clears any pending marker; a pull request
     * only records the pending marker (the served fields stay); a stale base changes nothing.
     */
    void settleChange(DefinitionRow row, ChangeProposalResult result, Runnable applyServed) {
        if (result instanceof ChangeProposalResult.DirectCommit direct) {
            applyServed.run();
            row.anchor(direct);
            row.pendingPrUrl().accept(null);
            row.save().run();
        } else if (result instanceof ChangeProposalResult.PullRequest pr) {
            row.markPending(pr.prUrl());
            row.save().run();
        }
    }

    /**
     * Removes a definition's file (compare-and-swap on its anchored blob sha) and settles the row: a
     * direct commit audits {@code <entityType>.deleted} and deletes the row; a pull request audits
     * {@code <entityType>.delete.proposed_pr} and leaves the definition serving, marked pending, until
     * the deletion merges (the sync removes the row); a stale base changes nothing and comes back as
     * {@link ChangeProposalResult.StaleBase} (HTTP 409 {@code STALE_BASE}). Like {@link #write}, only a
     * git stale base is reported to the conflict port; a gitless one is not a sync conflict (no branch
     * or file to reconcile), so every definition type behaves the same.
     */
    ChangeProposalResult delete(Target target, DefinitionRow row, String path, String baseBlobSha, String commitMessage,
                                String actorPrincipalId, String entityType, UUID entityId, JsonNode before) {
        UUID correlationId = UUID.randomUUID();
        GitWriteService.WriteResult writeResult = gitWriteService.deleteFile(new GitWriteService.DeleteChangeCommand(
                target.ref(path), baseBlobSha, target.protectedWrites(), commitMessage, correlationId));

        return switch (writeResult) {
            case GitWriteService.DirectCommitResult direct -> {
                auditService.record(ActorType.USER, actorPrincipalId, entityType + ".deleted", entityType, entityId,
                        before, null, direct.newCommitSha(), correlationId,
                        target.project().getOrganizationId(), target.projectId(), target.environmentId());
                row.delete().run();
                yield new ChangeProposalResult.DirectCommit(direct.newCommitSha(), direct.newBlobSha());
            }
            case GitWriteService.PullRequestResult pr -> {
                auditService.record(ActorType.USER, actorPrincipalId, entityType + ".delete.proposed_pr", entityType, entityId,
                        before, objectMapper.valueToTree(Map.of("prUrl", pr.prUrl())), null, correlationId,
                        target.project().getOrganizationId(), target.projectId(), target.environmentId());
                row.markPending(pr.prUrl());
                row.save().run();
                yield new ChangeProposalResult.PullRequest(pr.prNumber(), pr.prUrl(), pr.branchName());
            }
            case GitWriteService.StaleBaseResult stale -> {
                if (!GitRefs.gitless(target.project())) {
                    notifyStaleBase(target, entityType, entityId, baseBlobSha, stale);
                }
                yield new ChangeProposalResult.StaleBase(stale.currentBlobSha(), stale.yourBaseSha());
            }
        };
    }

    private void notifyStaleBase(Target target, String entityType, UUID entityId, String baseBlobSha,
                                 GitWriteService.StaleBaseResult stale) {
        conflictNotificationPort.notifyConflict(new ConflictNotification(
                target.environmentId(), entityType, entityId, ConflictKind.STALE_BASE,
                baseBlobSha, null, stale.currentBlobSha()));
    }
}
