package com.platform.application.project;

import com.platform.application.gitprovider.GitHostUrls;
import com.platform.application.gitprovider.GitWebhookRegistrationService;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.gitwrite.GitConfigurationGuard;
import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Thin read/create pass-through over {@code projects}, for {@code platform-api}'s controllers. */
@Service
public class ProjectService {

    private static final Logger log = LoggerFactory.getLogger(ProjectService.class);

    /** Same rule as frontend-next's {@code createProjectSchema}: lowercase letters, digits, hyphens. */
    private static final Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;
    private final GitChangeProposalService gitChangeProposalService;
    /** Optional: registers the inbound push webhook of a Gitea/GitLab project. */
    private final ObjectProvider<GitWebhookRegistrationService> gitWebhookRegistrationService;
    /** Optional: web URLs of git hosts (self-hosted included); absent → no URLs in summaries. */
    private final ObjectProvider<GitHostUrls> gitHostUrls;

    public ProjectService(
            ProjectRepository projectRepository,
            EnvironmentRepository environmentRepository,
            GitChangeProposalService gitChangeProposalService,
            ObjectProvider<GitWebhookRegistrationService> gitWebhookRegistrationService,
            ObjectProvider<GitHostUrls> gitHostUrls) {
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;
        this.gitChangeProposalService = gitChangeProposalService;
        this.gitWebhookRegistrationService = gitWebhookRegistrationService;
        this.gitHostUrls = gitHostUrls;
    }

    public List<ProjectSummary> listByOrganization(UUID organizationId) {
        return projectRepository.findByOrganizationId(organizationId).stream()
                .map(this::toSummary)
                .toList();
    }

    public Optional<ProjectSummary> get(UUID projectId) {
        return projectRepository.findById(projectId).map(this::toSummary);
    }

    /**
     * Creates a project row and seeds its {@code main} environment. Does not create the GitHub
     * repository itself — wiring {@code ProjectRepositoryProvisioner} into project creation (the
     * "create project in the UI creates a real repo" flow from the architecture doc's Phase 1
     * verification) is left as a follow-up; this covers the Postgres side other controllers need
     * to function against.
     */
    public ProjectSummary create(UUID organizationId, String name, String slug,
                                  String githubRepoOwner, String githubRepoName, Long githubInstallationId,
                                  String actorPrincipalId) {
        return create(organizationId, name, slug, GitProvider.GITHUB, githubRepoOwner, githubRepoName,
                githubInstallationId, actorPrincipalId);
    }

    /**
     * @param gitProvider which git host {@code repoOwner}/{@code repoName} live on — see
     *                    {@link GitProvider} and {@code V1__init.sql}'s comment on why these
     *                    params keep their {@code github}-prefixed names regardless of provider.
     */
    public ProjectSummary create(UUID organizationId, String name, String slug, GitProvider gitProvider,
                                  String githubRepoOwner, String githubRepoName, Long githubInstallationId,
                                  String actorPrincipalId) {
        String trimmedName = name == null ? "" : name.trim();
        String trimmedSlug = slug == null ? "" : slug.trim();
        if (trimmedName.isEmpty()) {
            throw new InvalidFieldException("name", "Name is required.");
        }
        if (gitProvider == GitProvider.GITLESS) {
            // Internal routing value of the gitless virtual repository, not a git host to connect.
            throw new InvalidFieldException("gitProvider", "gitProvider must be GITHUB, GITLAB or GITEA (omit the repository for a gitless project).");
        }
        if (trimmedSlug.isEmpty()) {
            throw new InvalidFieldException("slug", "Slug is required.");
        }
        if (!SLUG_PATTERN.matcher(trimmedSlug).matches()) {
            throw new InvalidFieldException("slug", "Use lowercase letters, numbers and hyphens only.");
        }
        // Pre-check so the common case gets a precise 409 instead of reaching the DB's
        // UNIQUE(organization_id, slug) - which used to surface as a 500. A concurrent
        // create that slips past this still hits the constraint; GlobalExceptionHandler maps that
        // DataIntegrityViolationException to the same 409 field error.
        if (projectRepository.findByOrganizationIdAndSlug(organizationId, trimmedSlug).isPresent()) {
            throw new FieldConflictException("slug", "A project with this slug already exists in this organization.");
        }
        ProjectEntity project = ProjectEntity.builder()
                .organizationId(organizationId)
                .name(trimmedName)
                .slug(trimmedSlug)
                .gitProvider(gitProvider == null ? GitProvider.GITHUB : gitProvider)
                .githubRepoOwner(githubRepoOwner)
                .githubRepoName(githubRepoName)
                .githubInstallationId(githubInstallationId)
                .createdAt(Instant.now())
                .build();
        project = projectRepository.save(project);

        // Gitea/GitLab: register the inbound push webhook so pushes made outside the app resync
        // automatically. Best-effort and idempotent (never throws; see GitWebhookRegistrationService).
        GitWebhookRegistrationService webhooks = gitWebhookRegistrationService.getIfAvailable();
        if (webhooks != null) {
            webhooks.ensureWebhook(project);
        }

        EnvironmentEntity mainEnvironment = EnvironmentEntity.builder()
                .projectId(project.getId())
                .name("main")
                .branchName("main")
                .isDefault(true)
                .isProtected(false)
                .writeMode(WriteMode.DIRECT)
                .protectionLevel("open")
                .createdAt(Instant.now())
                .build();
        mainEnvironment = environmentRepository.save(mainEnvironment);

        // Eager, best-effort Oracle provisioning for the seeded main environment (see
        // MainAgentProvisioner.getOrCreateMainAgent's javadoc for the full resolution
        // order/rationale) — non-fatal: a fresh project commonly has no git provider installation
        // yet, so a git write here routinely fails. The lazy path
        // (ChatExecutionService.startConversationForEnvironment / VoiceflowCompatService
        // .resolveAgentId) is the actual safety net for that common case; project creation itself
        // must never fail just because Oracle couldn't be provisioned yet.
        try {
            gitChangeProposalService.getOrCreateMainAgent(mainEnvironment.getId(), actorPrincipalId);
        } catch (RuntimeException e) {
            log.warn("Could not eagerly auto-provision the Oracle main agent for project {}'s main environment {} "
                            + "at creation time — this is expected when no git provider is configured yet; a "
                            + "conversation started against this environment will provision Oracle lazily "
                            + "instead. Cause: {}",
                    project.getId(), mainEnvironment.getId(), e.getMessage());
        }

        return toSummary(project);
    }

    ProjectSummary toSummary(ProjectEntity entity) {
        GitHostUrls hostUrls = gitHostUrls.getIfAvailable();
        boolean git = GitConfigurationGuard.isGitConfigured(entity) && hostUrls != null;
        return new ProjectSummary(
                entity.getId(), entity.getOrganizationId(), entity.getName(), entity.getSlug(),
                entity.getGitProvider(),
                entity.getGithubRepoOwner(), entity.getGithubRepoName(), entity.getGithubInstallationId(),
                git ? hostUrls.repoUrl(entity.getGitProvider(), entity.getGithubRepoOwner(), entity.getGithubRepoName()) : null,
                git ? hostUrls.hostBaseUrl(entity.getGitProvider()) : null);
    }
}
