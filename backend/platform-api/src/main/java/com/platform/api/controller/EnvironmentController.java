package com.platform.api.controller;

import com.platform.api.web.NotFound;
import org.springframework.security.access.prepost.PreAuthorize;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.api.security.OrgAccess;
import com.platform.application.environment.EnvironmentDeletionService;
import com.platform.application.environment.EnvironmentProtectionService;
import com.platform.application.environment.EnvironmentService;
import com.platform.application.environment.EnvironmentSummary;
import com.platform.application.environment.EnvironmentSyncSummary;
import com.platform.application.sync.EnvironmentResyncService;
import com.platform.application.sync.EnvironmentResyncService.EnvironmentResyncResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Thin pass-through to {@link EnvironmentService} (plus {@link EnvironmentResyncService} for {@link #resync}). */
@RestController
public class EnvironmentController {

    private final EnvironmentService environmentService;
    private final EnvironmentResyncService environmentResyncService;
    private final EnvironmentDeletionService environmentDeletionService;
    private final EnvironmentProtectionService environmentProtectionService;
    private final OrgAccess orgAccess;

    public EnvironmentController(EnvironmentService environmentService, EnvironmentResyncService environmentResyncService,
                                 EnvironmentDeletionService environmentDeletionService,
                                 EnvironmentProtectionService environmentProtectionService, OrgAccess orgAccess) {
        this.environmentService = environmentService;
        this.environmentResyncService = environmentResyncService;
        this.environmentDeletionService = environmentDeletionService;
        this.environmentProtectionService = environmentProtectionService;
        this.orgAccess = orgAccess;
    }

    /**
     * Deletes a non-default environment and everything scoped to it — see
     * {@link EnvironmentDeletionService}. 409 {@code DEFAULT_ENVIRONMENT} for the default one; 409
     * {@code HAS_FORKS} (forks in {@code usedBy}) when other environments were forked from it,
     * unless {@code confirmForks=true}.
     */
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @DeleteMapping("/api/v1/environments/{envId}")
    public ResponseEntity<Void> delete(
            @PathVariable UUID envId,
            @RequestParam(defaultValue = "false") boolean confirmForks,
            Authentication authentication) {
        environmentDeletionService.delete(envId, confirmForks, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/v1/projects/{projectId}/environments")
    public List<EnvironmentSummary> list(@PathVariable UUID projectId) {
        return environmentService.listByProject(projectId);
    }

    @GetMapping("/api/v1/environments/{envId}")
    public ResponseEntity<EnvironmentSummary> get(@PathVariable UUID envId) {
        return environmentService.get(envId).map(ResponseEntity::ok).orElseThrow(() -> NotFound.of("Environment", envId));
    }

    /**
     * {@code forkFromEnvironmentId} is optional: when present, the new environment's git branch is
     * created from that source environment's current branch tip (a real branch-from-branch fork)
     * instead of behaving like a plain, git-untouched create — see
     * {@link com.platform.application.environment.EnvironmentService#create(UUID, String, String, String, UUID)}.
     * {@code branchName} is required for a git-backed project (400 on {@code branchName}); a gitless
     * project may omit it, and the environment gets a virtual branch name derived from {@code name}
     * (its slug, suffixed {@code -2}, {@code -3}, … when taken).
     */
    public record CreateEnvironmentRequest(String name, String branchName, String writeMode, UUID forkFromEnvironmentId) {
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/environments")
    public ResponseEntity<EnvironmentSummary> create(
            @PathVariable UUID projectId, @RequestBody CreateEnvironmentRequest request, Authentication authentication) {
        EnvironmentSummary created = environmentService.create(
                projectId, request.name(), request.branchName(), request.writeMode(), request.forkFromEnvironmentId(),
                AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * Both fields optional. {@code mainAgentId}: the environment's main agent (permanent once set);
     * without {@code isProtected}, an omitted/null {@code mainAgentId} keeps its legacy meaning
     * (clear — refused once set). {@code isProtected} (ADMIN only, 403 otherwise): a protected
     * environment of a git-backed project gets UI edits as pull/merge requests; a protected gitless
     * environment refuses UI edits (409 {@code ENVIRONMENT_PROTECTED}) and only changes by a merge.
     */
    public record UpdateEnvironmentRequest(UUID mainAgentId, Boolean isProtected) {
    }

    @PatchMapping("/api/v1/environments/{envId}")
    public ResponseEntity<EnvironmentSummary> update(
            @PathVariable UUID envId, @RequestBody UpdateEnvironmentRequest request, Authentication authentication) {
        if (request.isProtected() != null && !orgAccess.atLeast("ADMIN")) {
            throw new AccessDeniedException("Changing environment protection requires the ADMIN role");
        }
        EnvironmentSummary summary = null;
        if (request.isProtected() == null || request.mainAgentId() != null) {
            summary = environmentService.setMainAgent(envId, request.mainAgentId());
        }
        if (request.isProtected() != null) {
            summary = environmentProtectionService.setProtected(envId, request.isProtected(),
                    AuthenticatedPrincipals.principalId(authentication));
        }
        return ResponseEntity.ok(summary);
    }

    /**
     * Aggregate git-sync status counts (clean/dirty/conflict) across this environment's git-backed
     * resources (agents, tools, knowledge bases) — backs the project overview page's "Live" column.
     * See {@link EnvironmentService#getSyncSummary} for exactly what's counted and why.
     */
    @GetMapping("/api/v1/environments/{envId}/sync-summary")
    public EnvironmentSyncSummary syncSummary(@PathVariable UUID envId) {
        return environmentService.getSyncSummary(envId);
    }

    /**
     * Full-branch-tree resync: scans {@code environmentId}'s branch for every tracked config file
     * currently on it and upserts each into Postgres — the manual trigger for content that reached
     * the branch some way other than this app's own write path (a hand-pushed commit, content on a
     * branch when the environment was first pointed at it, etc). See {@link
     * EnvironmentResyncService}'s javadoc for the full design and why this didn't already exist.
     */
    @PostMapping("/api/v1/environments/{envId}/resync")
    public EnvironmentResyncResult resync(@PathVariable UUID envId, Authentication authentication) {
        return environmentResyncService.resync(envId, AuthenticatedPrincipals.principalId(authentication));
    }
}
