package com.platform.application.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.gitwrite.GitRefs;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.ConfigFileParser;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import com.platform.sync.parsing.YamlConfigFileParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Full-branch-tree, provider-agnostic counterpart to {@link GitSyncEventHandler}: ingests a
 * branch's pre-existing or externally-authored content into Postgres, which webhook-driven sync
 * alone cannot do. {@link GitSyncEventHandler} only ever processes a webhook push's own
 * {@code changedFilePaths} (and is GitHub-only — {@code GitHubDataApiClient}-backed, wired only
 * from {@code BranchSyncCoordinator}'s webhook path); without this service, a branch pushed to
 * directly (via Gitea's own UI/API, `git push`, or a GitHub push with no webhook receiver
 * reachable) would stay unparsed, whichever the provider.
 *
 * <p>This service instead does a full tree scan (via {@link GitProviderPort#listTrackedFiles} —
 * see its javadoc) of whatever's actually on {@code environment.branchName}
 * right now, filters to the tracked config paths ({@link YamlConfigFileParser#isConfigFilePath}),
 * and upserts every one via the same {@link ConfigEntityUpsertService} {@link GitSyncEventHandler}
 * uses — so a resync and a webhook-driven sync can never disagree on what a given file's content
 * should become in Postgres. Every definition type (see the DefinitionTypeRegistry) upserted in one
 * pass is stamped with the same {@code branchHeadCommitSha} observed for this resync — the same
 * convention a direct-commit write already uses (one commit's sha stamped on every entity touched
 * by it, not literally "the last commit that specifically touched this one file").
 *
 * <p><b>Deletion</b>: a file that existed in Postgres but is no longer present on the branch IS
 * deleted (via {@link ConfigEntityUpsertService#deleteIfExists}, same shared service {@link
 * GitSyncEventHandler} now also calls for its own {@code changed-then-deleted} case) — live-tested
 * and confirmed this was NOT true of the first version of this pass (nor of the original webhook
 * path, ever): a deleted git file used to leave its Postgres row permanently orphaned, silently
 * still reporting {@code syncStatus: CLEAN} forever, visible as such in the real UI, with no signal
 * anywhere that the underlying file was gone. Fixed by diffing {@link
 * ConfigEntityUpsertService#currentFilePaths} against this resync's actual tracked-path set and
 * deleting whatever's no longer present — dependent rows cascade at the database level (see that
 * method's own javadoc for exactly which FKs and why this needs no manual cleanup in application
 * code).
 *
 * <p><b>Still out of scope</b>: re-linking {@code agent_tool_grants}/{@code
 * agent_subagent_edges}/{@code agent_knowledge_base_links} from the parsed refs — those need their
 * own dedicated write paths ({@code AgentToolGrantController}/{@code
 * AgentKnowledgeBaseLinkController}/{@code SubagentController}), called separately after a resync
 * if the git-authored file declared any.
 *
 * <p><b>Live-verified test matrix</b> (create/change/delete, each entity kind, content authored
 * entirely outside the app via raw Gitea API calls — never through this app's own write path):
 * agent create/change/delete (delete found and fixed the orphaned-row bug above; create/change
 * passed as designed), tool create/change/delete (all passed with zero additional code changes —
 * the same shared {@link ConfigEntityUpsertService} logic already covered them correctly), and
 * knowledge base create/change/delete (same — all passed unmodified, including confirming that a
 * KB deletion correctly clears the way for an explicit create of a fresh replacement, itself only
 * possible because the old row was genuinely gone — the one-per-environment check would reject it
 * otherwise). One real bug found in the whole matrix — fixing it once in the
 * entity-kind-agnostic shared service, rather than per-entity-kind, is exactly why the other five
 * delete/change cases needed no further changes at all.
 */
@Service
public class EnvironmentResyncService {

    private static final Logger log = LoggerFactory.getLogger(EnvironmentResyncService.class);

    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final GitProviderRegistry gitProviderRegistry;
    private final ConfigFileParser configFileParser;
    private final ConfigEntityUpsertService configEntityUpsertService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final AgentRepository agentRepository;

    public EnvironmentResyncService(
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            GitProviderRegistry gitProviderRegistry,
            ConfigFileParser configFileParser,
            ConfigEntityUpsertService configEntityUpsertService,
            AuditService auditService,
            ObjectMapper objectMapper,
            AgentRepository agentRepository) {
        this.agentRepository = agentRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.gitProviderRegistry = gitProviderRegistry;
        this.configFileParser = configFileParser;
        this.configEntityUpsertService = configEntityUpsertService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public record EnvironmentResyncResult(
            String headCommitSha, int filesScanned, int upserted, int deleted, List<String> errors) {
    }

    @Transactional
    public EnvironmentResyncResult resync(UUID environmentId, String actorPrincipalId) {
        return resync(environmentId, ActorType.USER, actorPrincipalId);
    }

    /**
     * Same full-tree resync, audited as {@code actorType}/{@code actorPrincipalId}: {@code SYSTEM}
     * for the automatic resyncs (after a repo-backed environment is created, or a push whose
     * changed files couldn't be determined; see {@link EnvironmentResyncTrigger}).
     */
    @Transactional
    public EnvironmentResyncResult resync(UUID environmentId, ActorType actorType, String actorPrincipalId) {
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
        ProjectEntity project = projectRepository.findById(environment.getProjectId())
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + environment.getProjectId()));

        // Git host or the gitless virtual repository: the same port, the same sync.
        GitProviderPort port = gitProviderRegistry.forProvider(GitRefs.provider(project));
        GitRepoRef repo = GitRefs.repo(project);
        String branch = environment.getBranchName();

        String headCommitSha = port.branchHeadCommitSha(repo, branch)
                .orElseThrow(() -> new NoSuchElementException(
                        "Branch " + branch + " not found on " + repo.owner() + "/" + repo.name()
                                + " — environment " + environmentId + " points at a branch that no longer exists"));

        List<String> trackedPaths = port.listTrackedFiles(repo, branch).stream()
                .filter(YamlConfigFileParser::isConfigFilePath)
                .toList();

        // Files whose Postgres row still exists but are no longer on the branch's current tree —
        // deleted since the last sync (see ConfigEntityUpsertService.deleteIfExists's javadoc for
        // why this wasn't handled at all before: an orphaned row used to sit there forever, still
        // reporting syncStatus CLEAN, with nothing to ever notice the underlying file was gone).
        Set<String> trackedPathSet = new HashSet<>(trackedPaths);
        Set<String> staleFilePaths = new HashSet<>(configEntityUpsertService.currentFilePaths(environmentId));
        staleFilePaths.removeAll(trackedPathSet);

        int deleted = 0;
        List<String> errors = new ArrayList<>();
        for (String staleFilePath : staleFilePaths) {
            try {
                if (configEntityUpsertService.deleteIfExists(environmentId, staleFilePath)) {
                    deleted++;
                }
            } catch (RuntimeException e) {
                errors.add(staleFilePath + " (delete): " + e.getMessage());
                log.warn("Failed to delete orphaned entity for {} at {}@{}: {}", staleFilePath, branch, environmentId, e.getMessage(), e);
            }
        }

        List<ParsedEntity> parsedEntities = new ArrayList<>();
        for (String path : trackedPaths) {
            if (!DefinitionKinds.isPrimaryPath(path)) {
                continue; // a companion file (skill reference): parsed with its primary file
            }
            try {
                Optional<GitFileContent> content = port.getFileContent(repo, path, branch);
                if (content.isEmpty()) {
                    // Race between listTrackedFiles and getFileContent (something deleted the file
                    // in between) — same "log and skip" tolerance GitSyncEventHandler.syncOneFile
                    // already applies to a changed-then-deleted path.
                    log.info("Tracked file {} listed but no longer present at {}@{} — skipping", path, branch, environmentId);
                    continue;
                }
                parsedEntities.add(configFileParser.parse(path, content.get().content(),
                        companions(port, repo, branch, path, trackedPaths)));
            } catch (RuntimeException e) {
                String message = path + ": " + e.getMessage();
                errors.add(message);
                log.warn("Failed to resync {} at {}@{}: {}", path, branch, environmentId, e.getMessage(), e);
            }
        }
        // Dependency-ordered (agents last, relations reconciled once everything exists).
        List<String> upsertErrors = configEntityUpsertService.upsertAll(environmentId, parsedEntities, headCommitSha);
        errors.addAll(upsertErrors);
        int upserted = parsedEntities.size() - (int) upsertErrors.stream().filter(e -> !e.contains(" (relations): ")).count();

        environment.setHeadCommitSha(headCommitSha);
        environment.setLastSyncedAt(Instant.now());
        // A branch that brought its own Oracle (a fork, an existing branch): it is the main agent.
        if (environment.getMainAgentId() == null) {
            agentRepository.findByEnvironmentIdAndSlug(environmentId, "oracle")
                    .ifPresent(oracle -> environment.setMainAgentId(oracle.getId()));
        }
        environmentRepository.save(environment);

        auditService.record(
                actorType,
                actorPrincipalId,
                "environment.resync",
                "environment",
                environmentId,
                null,
                objectMapper.valueToTree(Map.of(
                        "filesScanned", trackedPaths.size(), "upserted", upserted, "deleted", deleted, "errors", errors)),
                headCommitSha,
                null,
                project.getOrganizationId(),
                project.getId(),
                environmentId);

        return new EnvironmentResyncResult(headCommitSha, trackedPaths.size(), upserted, deleted, errors);
    }

    /** The companion files (a skill's references) of {@code primaryPath} among {@code trackedPaths}, path → content. */
    private static Map<String, String> companions(GitProviderPort port, GitRepoRef repo, String branch, String primaryPath,
                                                  List<String> trackedPaths) {
        var kind = DefinitionKinds.forPath(primaryPath).orElse(null);
        if (kind == null || kind.yaml()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String path : trackedPaths) {
            if (!path.equals(primaryPath) && kind.primaryPath(path).equals(primaryPath)) {
                port.getFileContent(repo, path, branch).ifPresent(c -> out.put(path, c.content()));
            }
        }
        return out;
    }
}
