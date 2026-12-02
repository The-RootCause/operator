package com.platform.api.controller;

import com.platform.api.web.NotFound;
import org.springframework.security.access.prepost.PreAuthorize;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.gitprovider.GitWebhookRegistrationResult;
import com.platform.application.gitprovider.GitWebhookRegistrationService;
import com.platform.application.project.ProjectService;
import com.platform.application.project.ProjectSummary;
import com.platform.domain.GitProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Thin pass-through to {@link ProjectService}. */
@RestController
public class ProjectController {

    private final ProjectService projectService;
    private final GitWebhookRegistrationService gitWebhookRegistrationService;

    public ProjectController(ProjectService projectService,
                             GitWebhookRegistrationService gitWebhookRegistrationService) {
        this.projectService = projectService;
        this.gitWebhookRegistrationService = gitWebhookRegistrationService;
    }

    @GetMapping("/api/v1/orgs/{orgId}/projects")
    public List<ProjectSummary> list(@PathVariable UUID orgId) {
        return projectService.listByOrganization(orgId);
    }

    @GetMapping("/api/v1/projects/{projectId}")
    public ResponseEntity<ProjectSummary> get(@PathVariable UUID projectId) {
        return projectService.get(projectId).map(ResponseEntity::ok).orElseThrow(() -> NotFound.of("Project", projectId));
    }

    /** {@code gitProvider} is optional and defaults to {@link GitProvider#GITHUB} when omitted/null — pre-existing callers need no change. */
    public record CreateProjectRequest(String name, String slug, GitProvider gitProvider,
                                        String githubRepoOwner, String githubRepoName,
                                        Long githubInstallationId) {
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/orgs/{orgId}/projects")
    public ResponseEntity<ProjectSummary> create(
            @PathVariable UUID orgId, @RequestBody CreateProjectRequest request, Authentication authentication) {
        ProjectSummary created = projectService.create(
                orgId, request.name(), request.slug(), request.gitProvider(),
                request.githubRepoOwner(), request.githubRepoName(),
                request.githubInstallationId(),
                AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * Re-registers (idempotently) the Gitea/GitLab push webhook of a project. Always 200 with the
     * outcome in the body ({@code registered=false} + message when the git host refused); 400 for a
     * GitHub or gitless project.
     */
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/git-webhook")
    public GitWebhookRegistrationResult reregisterGitWebhook(@PathVariable UUID projectId) {
        return gitWebhookRegistrationService.reregister(projectId);
    }
}
