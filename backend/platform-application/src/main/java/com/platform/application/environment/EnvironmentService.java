package com.platform.application.environment;

import com.platform.application.definition.ProjectSettingsDefinitionType;
import com.platform.application.gitwrite.DeclarationChangeService;
import com.platform.application.gitwrite.EnvironmentForkService;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.gitwrite.GitConfigurationGuard;
import com.platform.application.project.ProjectService;
import com.platform.application.sync.EnvironmentResyncTrigger;
import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/** Thin read/create pass-through over {@code environments}, for {@code platform-api}'s controllers. */
@Service
public class EnvironmentService {

    /** The main (Oracle) agent's slug ({@code MainAgentProvisioner.getOrCreateMainAgent}). */
    private static final String MAIN_AGENT_SLUG = "oracle";

    private static final Logger log = LoggerFactory.getLogger(EnvironmentService.class);

    private final EnvironmentRepository environmentRepository;
    private final AgentRepository agentRepository;
    private final ToolRepository toolRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final ProjectRepository projectRepository;
    private final GitProviderRegistry gitProviderRegistry;
    private final GitChangeProposalService gitChangeProposalService;
    private final EnvironmentForkService environmentForkService;
    /** Functions (docs/functions.md), counted in the sync summary. */
    private final FunctionRepository functionRepository;
    /** Optional: writes {@code project.yaml} when the main agent is set (both beans, or neither is used). */
    private final ObjectProvider<DeclarationChangeService> declarationChanges;
    private final ObjectProvider<ProjectSettingsDefinitionType> projectSettingsType;
    /** Optional: resyncs a new environment from its branch. */
    private final ObjectProvider<EnvironmentResyncTrigger> resyncTrigger;

    public EnvironmentService(
            EnvironmentRepository environmentRepository,
            AgentRepository agentRepository,
            ToolRepository toolRepository,
            KnowledgeBaseRepository knowledgeBaseRepository,
            ProjectRepository projectRepository,
            GitProviderRegistry gitProviderRegistry,
            GitChangeProposalService gitChangeProposalService,
            EnvironmentForkService environmentForkService,
            FunctionRepository functionRepository,
            ObjectProvider<DeclarationChangeService> declarationChanges,
            ObjectProvider<ProjectSettingsDefinitionType> projectSettingsType,
            ObjectProvider<EnvironmentResyncTrigger> resyncTrigger) {
        this.functionRepository = functionRepository;
        this.declarationChanges = declarationChanges;
        this.projectSettingsType = projectSettingsType;
        this.resyncTrigger = resyncTrigger;
        this.environmentRepository = environmentRepository;
        this.agentRepository = agentRepository;
        this.toolRepository = toolRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.projectRepository = projectRepository;
        this.gitProviderRegistry = gitProviderRegistry;
        this.gitChangeProposalService = gitChangeProposalService;
        this.environmentForkService = environmentForkService;
    }

    public List<EnvironmentSummary> listByProject(UUID projectId) {
        return environmentRepository.findByProjectId(projectId).stream()
                .map(EnvironmentService::toSummary)
                .toList();
    }

    public Optional<EnvironmentSummary> get(UUID environmentId) {
        return environmentRepository.findById(environmentId).map(EnvironmentService::toSummary);
    }

    public EnvironmentSummary create(UUID projectId, String name, String branchName, String writeMode, String actorPrincipalId) {
        return create(projectId, name, branchName, writeMode, null, actorPrincipalId);
    }

    /**
     * Creates a new environment, <b>always</b> backed by a real git branch — never a Postgres-only
     * row pointing at a branch that doesn't exist in the provider. The source branch to fork from is
     * {@code forkFromEnvironmentId}'s current branch tip when given, otherwise this project's
     * default (e.g. {@code main}) environment's branch — either way, a real
     * {@link GitProviderPort#createBranch} call via the project's own {@link GitProviderRegistry}-
     * resolved provider (GitHub/GitLab/Gitea — whichever {@code project.getGitProvider()} says),
     * the same provider-agnostic seam every other git-write path in this codebase goes through (see
     * {@code backend/CLAUDE.md}'s "GitProviderPort" section).
     *
     * <p><b>Fixes a real, reachable gap</b>: before this, only the fork path created a real branch
     * (and did so via a GitHub-only call, {@code GitHubDataApiClient.createBranchFrom} — broken for
     * a Gitea/GitLab-backed project even when forking); the plain, non-fork path saved an
     * {@code Environment} row with an arbitrary {@code branchName} and never touched git at all. Any
     * later git-write against that environment (agent/tool/knowledge-base create or edit) would then
     * 500 the first time it tried to read/write a file on a branch that was never created — reproduced
     * live by creating a knowledge base through the {@code GitChangeProposalService} write path.
     *
     * <p>If no default environment can be found for this project (shouldn't happen — every project
     * gets one at creation, see {@link ProjectService#create}), this throws
     * {@link IllegalStateException} rather than silently falling back to guessing a branch name.
     *
     * <p>If no GitHub App installation is registered for the project (the documented, expected gap
     * for a GitHub project whose {@code github_repo_owner}/{@code github_repo_name} aren't set — see
     * {@code backend/CLAUDE.md}), or the configured Gitea/GitLab instance is unreachable, this
     * propagates the same {@link com.platform.sync.git.GitProviderException}/
     * {@code GitHubSyncException} every other git-write path throws; it is not caught or masked
     * here — better a loud, immediate failure at creation time than a silently-broken environment.
     *
     * <p><b>Pointing at an already-existing branch</b>: if {@code branchName} already exists on the
     * provider (checked via {@link GitProviderPort#branchHeadCommitSha} first), this environment is
     * simply pointed at its current tip instead of calling {@link GitProviderPort#createBranch} —
     * previously that call always assumed the branch name was brand-new and failed
     * outright (a provider-side "branch already exists" conflict) otherwise, making it structurally
     * impossible to onboard an environment onto a branch that already has content — e.g. one
     * authored directly against the git provider, outside this app entirely. {@code
     * forkFromEnvironmentId} and an already-existing {@code branchName} are mutually exclusive
     * (fork always creates a fresh branch); the existing-branch path ignores {@code
     * forkFromEnvironmentId} if both happen to be set, since there is nothing left to fork from once
     * the target branch is confirmed to already exist.
     */
    public EnvironmentSummary create(
            UUID projectId, String name, String branchName, String writeMode, UUID forkFromEnvironmentId,
            String actorPrincipalId) {
        ProjectEntity project = projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + projectId));

        if (name == null || name.isBlank()) {
            throw new InvalidFieldException("name", "Name is required.");
        }
        boolean gitless = !GitConfigurationGuard.isGitConfigured(project);
        if (branchName == null || branchName.isBlank()) {
            if (!gitless) {
                throw new InvalidFieldException("branchName", "Branch is required.");
            }
            // A gitless project has no real branches: the name is only the environment's key in its
            // virtual repository (and the runtime `versionID` alias), so derive one from the name.
            branchName = virtualBranchName(projectId, name);
        }
        // UNIQUE(project_id, branch_name): pre-checked BEFORE any git call, so a duplicate neither
        // creates a stray branch nor reaches the constraint as an opaque error. A concurrent create
        // that slips past still gets the same 409 field error via GlobalExceptionHandler.
        if (environmentRepository.findByProjectIdAndBranchName(projectId, branchName).isPresent()) {
            throw new FieldConflictException("branchName",
                    "An environment already uses branch '" + branchName + "' in this project.");
        }

        if (gitless) {
            return createGitless(project, name, branchName, writeMode, forkFromEnvironmentId, actorPrincipalId);
        }

        GitProviderPort provider = gitProviderRegistry.forProvider(project.getGitProvider());
        GitRepoRef repo = new GitRepoRef(project.getGithubRepoOwner(), project.getGithubRepoName());

        Optional<String> existingBranchHeadSha = provider.branchHeadCommitSha(repo, branchName);
        String headCommitSha;
        if (existingBranchHeadSha.isPresent()) {
            headCommitSha = existingBranchHeadSha.get();
        } else {
            String sourceBranchName;
            if (forkFromEnvironmentId != null) {
                EnvironmentEntity sourceEnvironment = environmentRepository.findById(forkFromEnvironmentId)
                        .orElseThrow(() -> new NoSuchElementException(
                                "Fork source environment not found: " + forkFromEnvironmentId));
                if (!sourceEnvironment.getProjectId().equals(projectId)) {
                    throw new IllegalArgumentException(
                            "Fork source environment " + forkFromEnvironmentId + " does not belong to project " + projectId);
                }
                sourceBranchName = sourceEnvironment.getBranchName();
            } else {
                sourceBranchName = defaultEnvironmentBranchName(projectId);
            }
            headCommitSha = provider.createBranch(repo, branchName, sourceBranchName);
        }

        EnvironmentEntity entity = EnvironmentEntity.builder()
                .projectId(projectId)
                .name(name)
                .branchName(branchName)
                .isDefault(false)
                .isProtected(false)
                .writeMode(writeMode == null ? WriteMode.DIRECT : WriteMode.valueOf(writeMode))
                .protectionLevel("open")
                .headCommitSha(headCommitSha)
                // Only a real fork has lineage: pointing at an existing branch ignores the fork source.
                .forkedFromEnvironmentId(existingBranchHeadSha.isEmpty() ? forkFromEnvironmentId : null)
                .createdAt(Instant.now())
                .build();
        EnvironmentEntity saved = environmentRepository.save(entity);
        // Variables / state declarations / webhooks are Postgres-only even for a git-backed project,
        // so a real branch fork still has to copy them.
        if (forkFromEnvironmentId != null && existingBranchHeadSha.isEmpty()) {
            environmentForkService.copyEnvironmentSettings(forkFromEnvironmentId, saved.getId());
        }
        // Eager, best-effort Oracle provisioning (see MainAgentProvisioner.getOrCreateMainAgent's
        // javadoc for the full resolution order/rationale) — non-fatal: a fresh environment commonly
        // has no git provider installation yet, so a git write here routinely fails. The lazy path
        // (ChatExecutionService.startConversationForEnvironment / VoiceflowCompatService
        // .resolveAgentId) is the actual safety net for that common case.
        // A branch that already carries agents/oracle/agent.yaml (a fork, or an existing branch) gets its
        // Oracle from the resync below instead: writing a new one would only hit a stale base (and leave
        // a spurious sync conflict behind).
        boolean branchHasOracle = branchHasMainAgentFile(provider, repo, branchName);
        try {
            if (!branchHasOracle) {
                UUID mainAgentId = gitChangeProposalService.getOrCreateMainAgent(saved.getId(), actorPrincipalId);
                saved.setMainAgentId(mainAgentId);
            }
        } catch (RuntimeException e) {
            log.warn("Could not eagerly auto-provision the Oracle main agent for environment {} at creation time "
                            + "— this is expected when no git provider is configured yet; a conversation started "
                            + "against this environment will provision Oracle lazily instead. Cause: {}",
                    saved.getId(), e.getMessage());
        }
        // The new branch (a fork, or an existing branch) already has content in the repo that isn't in
        // Postgres yet: resync it from the branch, after commit and off the request thread.
        EnvironmentResyncTrigger resync = resyncTrigger.getIfAvailable();
        if (resync != null) {
            resync.requestResync(saved.getId(), "environment-create");
        }
        return toSummary(saved);
    }

    private static boolean branchHasMainAgentFile(GitProviderPort provider, GitRepoRef repo, String branchName) {
        try {
            return provider.getFileContent(repo,
                    DefinitionKinds.AGENT.filePath(MAIN_AGENT_SLUG), branchName).isPresent();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * A gitless environment's branch name when none is given: the slug of {@code name} (lower case,
     * runs of anything but {@code a-z0-9} turned into {@code -}; {@code env} when nothing is left),
     * suffixed {@code -2}, {@code -3}, … until no environment of the project uses it.
     */
    String virtualBranchName(UUID projectId, String name) {
        String slug = slugOf(name);
        String candidate = slug;
        for (int n = 2; environmentRepository.findByProjectIdAndBranchName(projectId, candidate).isPresent(); n++) {
            candidate = slug + "-" + n;
        }
        return candidate;
    }

    static String slugOf(String name) {
        String slug = name == null ? "" : Normalizer.normalize(name, Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.length() > 60) {
            slug = slug.substring(0, 60).replaceAll("-+$", "");
        }
        return slug.isEmpty() ? "env" : slug;
    }

    /**
     * Gitless counterpart to the git-backed {@link #create} path above: no
     * {@link GitProviderPort#branchHeadCommitSha}/{@link GitProviderPort#createBranch} call at all
     * — the new {@link EnvironmentEntity} is saved with {@code headCommitSha=null} (there is no
     * branch, so there is no head commit to record). When {@code forkFromEnvironmentId} is given,
     * "forking" a gitless environment has no branch to create either — its entire effect is a real
     * deep copy of the source environment's current agent/tool/knowledge-base rows (plus their
     * join-table rows) into the new environment, performed by {@link EnvironmentForkService}, which
     * also captures the fork-time {@code environment_fork_snapshots} rows a later, separate
     * three-way diff/merge pass will need as its merge base. Same cross-project-fork rejection as
     * the git-backed path: the fork source must belong to the same project.
     */
    private EnvironmentSummary createGitless(
            ProjectEntity project, String name, String branchName, String writeMode, UUID forkFromEnvironmentId,
            String actorPrincipalId) {
        UUID projectId = project.getId();

        if (forkFromEnvironmentId != null) {
            EnvironmentEntity sourceEnvironment = environmentRepository.findById(forkFromEnvironmentId)
                    .orElseThrow(() -> new NoSuchElementException(
                            "Fork source environment not found: " + forkFromEnvironmentId));
            if (!sourceEnvironment.getProjectId().equals(projectId)) {
                throw new IllegalArgumentException(
                        "Fork source environment " + forkFromEnvironmentId + " does not belong to project " + projectId);
            }
        }

        EnvironmentEntity entity = EnvironmentEntity.builder()
                .projectId(projectId)
                .name(name)
                .branchName(branchName)
                .isDefault(false)
                .isProtected(false)
                .writeMode(writeMode == null ? WriteMode.DIRECT : WriteMode.valueOf(writeMode))
                .protectionLevel("open")
                .headCommitSha(null)
                .forkedFromEnvironmentId(forkFromEnvironmentId)
                .createdAt(Instant.now())
                .build();
        EnvironmentEntity saved = environmentRepository.save(entity);
        if (forkFromEnvironmentId != null) {
            // Settings (variable values) first, so indexing the copied variables.yaml keeps them.
            environmentForkService.copyEnvironmentSettings(forkFromEnvironmentId, saved.getId());
            environmentForkService.forkGitlessContent(forkFromEnvironmentId, saved.getId());
        }

        // Same eager, best-effort Oracle provisioning as the git-backed path — routed through
        // MainAgentProvisioner.getOrCreateMainAgent -> proposeNewAgent exactly the same way,
        // which resolves this (gitless) project fresh and takes its own gitless branch, so Oracle
        // ends up as a plain Postgres row here too, no different from any other gitless agent.
        try {
            UUID mainAgentId = gitChangeProposalService.getOrCreateMainAgent(saved.getId(), actorPrincipalId);
            saved.setMainAgentId(mainAgentId);
        } catch (RuntimeException e) {
            log.warn("Could not eagerly auto-provision the Oracle main agent for gitless environment {} at creation "
                            + "time. Cause: {}", saved.getId(), e.getMessage());
        }
        return toSummary(saved);
    }

    /**
     * The branch name of this project's default environment (the one flagged {@code isDefault} —
     * normally {@code main}, seeded by {@link ProjectService#create}) — the source branch a
     * plain (non-fork) {@link #create} call branches its new environment from. There is no
     * repository-level derived query for this (only one row per project is ever expected to carry
     * the flag, and {@link EnvironmentRepository#findByProjectId} is already loaded for the
     * fork-source-project-mismatch check above in the fork path — this mirrors that same "load all,
     * filter in memory" shape for the non-fork path instead of adding a second query method for a
     * single-row lookup).
     */
    private String defaultEnvironmentBranchName(UUID projectId) {
        return environmentRepository.findByProjectId(projectId).stream()
                .filter(EnvironmentEntity::isDefault)
                .min(Comparator.comparing(EnvironmentEntity::getCreatedAt))
                .map(EnvironmentEntity::getBranchName)
                .orElseThrow(() -> new IllegalStateException(
                        "Project " + projectId + " has no default environment to branch a new environment from"));
    }

    /**
     * Sets this environment's designated entry ("Oracle") agent — a strictly one-time, first-set-
     * only operation. Validates the agent actually belongs to this environment — a main agent from
     * another environment would never resolve correctly at conversation-routing time.
     *
     * <p><b>Oracle invariant: permanent once set — forced, no backward-compatibility exception.</b>
     * Re-pointing an already-set main agent to a <em>different</em> existing agent is deliberately
     * not supported (no "admin recovery" escape hatch): once {@code mainAgentId} is non-null, this
     * method rejects (400, via {@link IllegalArgumentException}) <em>any</em> attempt to change it —
     * clearing it (null) and re-pointing it to a different agent are both refused identically. The
     * only value this method will silently no-op on is passing back the environment's own current
     * {@code mainAgentId} (both null, or the same id) — that's not a "change" at all. Deleting the
     * main agent's underlying {@code AgentEntity} row is documented, not enforced, here — see
     * {@code AgentController}'s class javadoc: no agent-delete endpoint exists yet.
     */
    public EnvironmentSummary setMainAgent(UUID environmentId, UUID mainAgentId) {
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
        UUID currentMainAgentId = environment.getMainAgentId();

        if (currentMainAgentId != null) {
            if (!currentMainAgentId.equals(mainAgentId)) {
                throw new IllegalArgumentException(
                        "This environment's main (Oracle) agent is permanent once set — it cannot be cleared "
                                + "or re-pointed to a different agent.");
            }
            // Same value as already set -- not a real change, nothing to do.
            return toSummary(environment);
        }

        if (mainAgentId == null) {
            // Both null -- nothing to do.
            return toSummary(environment);
        }

        AgentEntity agent = agentRepository.findById(mainAgentId)
                .orElseThrow(() -> new IllegalArgumentException("Agent not found: " + mainAgentId));
        if (!agent.getEnvironmentId().equals(environmentId)) {
            throw new IllegalArgumentException("Agent " + mainAgentId + " does not belong to environment " + environmentId);
        }
        // project.yaml `main_agent: <slug>` goes through the git change path; a pull request leaves
        // the environment as it is until the merge is synced.
        DeclarationChangeService declarations = declarationChanges.getIfAvailable();
        ProjectSettingsDefinitionType settingsType = projectSettingsType.getIfAvailable();
        if (declarations != null && settingsType != null) {
            var result = declarations.propose(environmentId, settingsType.toParsed(agent.getSlug()),
                    "Set main agent " + agent.getSlug(), null);
            if (DeclarationChangeService.pendingPrUrl(result) != null) {
                return toSummary(environment);
            }
        }
        environment.setMainAgentId(mainAgentId);
        return toSummary(environmentRepository.save(environment));
    }

    /**
     * Aggregate {@code sync_status} counts across this environment's git-backed resources, for the
     * project overview page's "Live" column (what fraction of an environment's definitions are
     * published/{@code CLEAN} vs. drafted/{@code DIRTY} vs. {@code CONFLICT}).
     *
     * <p>Covers the git-backed resource types this frontend surfaces.
     */
    public EnvironmentSyncSummary getSyncSummary(UUID environmentId) {
        if (environmentRepository.findById(environmentId).isEmpty()) {
            throw new NoSuchElementException("Environment not found: " + environmentId);
        }
        long clean = countAcrossResources(environmentId, SyncStatus.CLEAN);
        long dirty = countAcrossResources(environmentId, SyncStatus.DIRTY);
        long conflict = countAcrossResources(environmentId, SyncStatus.CONFLICT);
        return new EnvironmentSyncSummary(environmentId, clean, dirty, conflict, clean + dirty + conflict);
    }

    private long countAcrossResources(UUID environmentId, SyncStatus syncStatus) {
        return agentRepository.countByEnvironmentIdAndSyncStatus(environmentId, syncStatus)
                + toolRepository.countByEnvironmentIdAndSyncStatus(environmentId, syncStatus)
                + knowledgeBaseRepository.countByEnvironmentIdAndSyncStatus(environmentId, syncStatus)
                + functionRepository.countByEnvironmentIdAndSyncStatus(environmentId, syncStatus);
    }

    static EnvironmentSummary toSummary(EnvironmentEntity entity) {
        return new EnvironmentSummary(
                entity.getId(), entity.getProjectId(), entity.getName(), entity.getBranchName(),
                entity.isDefault(), entity.isProtected(), entity.getWriteMode().name(), entity.getHeadCommitSha(),
                entity.getMainAgentId(), entity.getForkedFromEnvironmentId());
    }
}
