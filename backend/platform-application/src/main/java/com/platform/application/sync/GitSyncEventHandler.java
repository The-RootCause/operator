package com.platform.application.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.ChangeOrigin;
import com.platform.sync.ConfigFileParser;
import com.platform.sync.EnvironmentSyncListener;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The backend's implementation of {@code platform-syncintegration}'s
 * {@link EnvironmentSyncListener}: for every changed tracked config file in a branch update (a push
 * webhook from GitHub, Gitea or GitLab), fetches its content at the new commit, parses it, and
 * upserts the corresponding Postgres row (matched by {@code environment_id}+{@code slug}), all in
 * one transaction, then writes the audit row ({@code GITHUB} actor for GitHub pushes, {@code
 * SYSTEM}/{@code gitea}|{@code gitlab} otherwise).
 *
 * <p><b>Provider-neutral</b>: file content is read through the project's {@link GitProviderPort}
 * ({@link GitProviderRegistry}, keyed off {@code projects.git_provider}) at the branch's current head
 * (the push's commit sha when the head can't be read), which every adapter passes through as the
 * {@code ref}; see {@link #onBranchUpdated} for why a late delivery must not apply an older commit. For GitHub this is the same Contents API
 * call {@code GitHubDataApiClient.fileContentOrNull} made directly before (the GitHub adapter wraps
 * it 1:1).
 *
 * <p><b>Adaptation</b>: {@code Agent.spec}/{@code Tool.jsonSchema} etc. are populated via
 * {@code ObjectMapper.valueToTree(parsedEntity)} — a faithful structured representation of the
 * parsed YAML, not byte-for-byte the original.
 *
 * <p><b>File deletions</b> (a tracked path that no longer exists at the new commit) delete the
 * matching Postgres row via {@link ConfigEntityUpsertService#deleteIfExists}, same as {@code
 * EnvironmentResyncService}'s full-tree diff. Agent relations (grants, KB links, edges) are reconciled
 * from agent.yaml by {@link ConfigEntityUpsertService#upsertAll} (agents last). A changed skill
 * reference re-syncs its skill from SKILL.md with every companion file. The "parsed entity → row" logic is shared with {@code
 * EnvironmentResyncService} through {@link ConfigEntityUpsertService}.
 *
 * <p>{@link #onBranchFullResyncRequested} (a push whose changed files couldn't be determined) hands
 * the environment to {@link EnvironmentResyncTrigger} for a full-tree resync.
 */
@Service
public class GitSyncEventHandler implements EnvironmentSyncListener {

    private static final Logger log = LoggerFactory.getLogger(GitSyncEventHandler.class);

    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final GitProviderRegistry gitProviderRegistry;
    private final ConfigFileParser configFileParser;
    private final ConfigEntityUpsertService configEntityUpsertService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    private final ObjectProvider<EnvironmentResyncTrigger> resyncTrigger;

    public GitSyncEventHandler(
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            GitProviderRegistry gitProviderRegistry,
            ConfigFileParser configFileParser,
            ConfigEntityUpsertService configEntityUpsertService,
            AuditService auditService,
            ObjectMapper objectMapper,
            ObjectProvider<EnvironmentResyncTrigger> resyncTrigger) {
        this.resyncTrigger = resyncTrigger;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.gitProviderRegistry = gitProviderRegistry;
        this.configFileParser = configFileParser;
        this.configEntityUpsertService = configEntityUpsertService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public void onBranchUpdated(UUID environmentId, String newCommitSha, ChangeOrigin origin) {
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new IllegalArgumentException("Environment not found: " + environmentId));
        ProjectEntity project = projectRepository.findById(environment.getProjectId())
                .orElseThrow(() -> new IllegalArgumentException("Project not found: " + environment.getProjectId()));

        GitProviderPort port = gitProviderRegistry.forProvider(project.getGitProvider());
        GitRepoRef repo = new GitRepoRef(project.getGithubRepoOwner(), project.getGithubRepoName());
        // A change to a multi-file definition's companion (a skill reference) re-syncs the whole
        // definition from its primary file, once.
        Set<String> primaryPaths = new LinkedHashSet<>();
        for (String changed : origin.changedFilePaths()) {
            DefinitionKinds.forPath(changed)
                    .ifPresentOrElse(kind -> primaryPaths.add(kind.primaryPath(changed)), () -> primaryPaths.add(changed));
        }

        // Read the pushed paths at the branch's CURRENT head, not at the push's own commit. Push
        // webhooks are delivered asynchronously (Gitea queues them) and can overlap or arrive after
        // the platform already wrote a newer commit and anchored its rows to it: applying the older
        // commit's file then put an outdated blob sha back on the row, and every following edit of
        // that definition failed its compare-and-swap with 409 STALE_BASE until another push
        // arrived. At the head, a late delivery re-applies the latest content (a no-op), and a
        // file deleted since then is removed. The head is checked again after reading, so a commit
        // that lands meanwhile is picked up rather than overwritten.
        String syncSha = branchHead(port, repo, environment.getBranchName()).orElse(newCommitSha);
        List<ParsedEntity> parsedEntities = readFiles(environmentId, port, repo, primaryPaths, syncSha);
        for (int attempt = 0; attempt < MAX_HEAD_RECHECKS; attempt++) {
            String headNow = branchHead(port, repo, environment.getBranchName()).orElse(syncSha);
            if (headNow.equals(syncSha)) {
                break;
            }
            syncSha = headNow;
            parsedEntities = readFiles(environmentId, port, repo, primaryPaths, syncSha);
        }
        if (!syncSha.equals(newCommitSha)) {
            log.info("Push {} to environment {}: synced {} at the branch head {}", newCommitSha, environmentId,
                    primaryPaths, syncSha);
        }

        // Dependency-ordered upsert: agents last, relations reconciled once everything in the push exists.
        configEntityUpsertService.upsertAll(environmentId, parsedEntities, syncSha);

        environment.setHeadCommitSha(syncSha);
        environment.setLastSyncedAt(Instant.now());
        environmentRepository.save(environment);

        boolean github = project.getGitProvider() == GitProvider.GITHUB;
        auditService.record(
                github ? ActorType.GITHUB : ActorType.SYSTEM,
                github ? "github" : project.getGitProvider().name().toLowerCase(),
                "environment.sync",
                "environment",
                environmentId,
                null,
                objectMapper.valueToTree(origin),
                newCommitSha,
                origin.correlationId(),
                project.getOrganizationId(),
                project.getId(),
                environmentId);
    }

    @Override
    public void onBranchFullResyncRequested(UUID environmentId, String newCommitSha) {
        EnvironmentResyncTrigger trigger = resyncTrigger.getIfAvailable();
        if (trigger == null) {
            log.warn("Full resync requested for environment {} at {} but no resync trigger is wired", environmentId, newCommitSha);
            return;
        }
        trigger.requestResync(environmentId, "push");
    }

    /** How often the branch head is re-read when it moved while the pushed files were being read. */
    static final int MAX_HEAD_RECHECKS = 3;

    private List<ParsedEntity> readFiles(UUID environmentId, GitProviderPort port, GitRepoRef repo,
                                         Set<String> paths, String sha) {
        List<ParsedEntity> parsedEntities = new ArrayList<>();
        for (String path : paths) {
            try {
                ParsedEntity parsed = syncOneFile(environmentId, port, repo, path, sha);
                if (parsed != null) {
                    parsedEntities.add(parsed);
                }
            } catch (RuntimeException e) {
                // A single malformed/unreachable file shouldn't abort the whole branch sync;
                // log and continue so the rest of the push's changes still land.
                log.warn("Failed to sync {} at {}@{}: {}", path, sha, environmentId, e.getMessage(), e);
            }
        }
        return parsedEntities;
    }

    /** The branch's tip, or empty when the host can't tell (the push's own commit is used then). */
    private static Optional<String> branchHead(GitProviderPort port, GitRepoRef repo, String branch) {
        if (branch == null || branch.isBlank()) {
            return Optional.empty();
        }
        try {
            return port.branchHeadCommitSha(repo, branch).filter(sha -> !sha.isBlank());
        } catch (RuntimeException e) {
            log.debug("Could not read the head of {}/{}@{}: {}", repo.owner(), repo.name(), branch, e.getMessage());
            return Optional.empty();
        }
    }

    /** Fetches and parses one changed file; deletes its row when the file is gone (returns null then). */
    private ParsedEntity syncOneFile(UUID environmentId, GitProviderPort port, GitRepoRef repo, String path, String newCommitSha) {
        Optional<GitFileContent> content = port.getFileContent(repo, path, newCommitSha);
        if (content.isEmpty()) {
            // Genuinely deleted at the push's new head — deleteIfExists is a no-op if no matching
            // row exists (e.g. a path that was never actually tracked).
            boolean deletedRow = configEntityUpsertService.deleteIfExists(environmentId, path);
            log.info("Tracked file {} not found at {} ({}) — {}", path, newCommitSha,
                    deletedRow ? "deleted" : "likely deleted before it was ever synced",
                    deletedRow ? "removed its Postgres row" : "nothing to remove");
            return null;
        }
        return configFileParser.parse(path, content.get().content(), companions(port, repo, path, newCommitSha));
    }

    /**
     * A multi-file definition's companion files (a skill's references), path → content; empty for a
     * single-file kind. Listed from the commit's tree through the project's provider port, so a
     * GitHub, Gitea or GitLab push syncs skills the same way.
     */
    private static Map<String, String> companions(GitProviderPort port, GitRepoRef repo, String primaryPath,
                                                            String commitSha) {
        var kind = DefinitionKinds.forPath(primaryPath).orElse(null);
        if (kind == null || kind.yaml()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String path : port.listTrackedFiles(repo, commitSha)) {
            if (!path.equals(primaryPath) && kind.matches(path) && kind.primaryPath(path).equals(primaryPath)) {
                port.getFileContent(repo, path, commitSha).ifPresent(c -> out.put(path, c.content()));
            }
        }
        return out;
    }
}
