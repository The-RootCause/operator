package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.domain.GitRef;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import com.platform.sync.serialize.YamlEntitySerializer;
import com.platform.sync.write.GitWriteService;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * The change path for environment-level declaration files ({@code variables.yaml},
 * {@code state/variables.yaml}, {@code project.yaml}): the caller renders the whole desired document
 * from the rows it is about to write, this service commits it (open environment), opens a pull
 * request (protected environment) — a gitless project's virtual repository commits like an open
 * environment — and the caller applies its row change only on a {@link ChangeProposalResult.DirectCommit}.
 *
 * <p>The document is regenerated from the database, so the compare-and-swap base is the file's
 * current blob (read right before the write): a concurrent edit of the same file between the read
 * and the write is the only stale case, reported as {@link StaleBaseException}.
 */
@Service
public class DeclarationChangeService {

    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final GitWriteService gitWriteService;
    private final GitProviderRegistry gitProviderRegistry;
    private final YamlEntitySerializer serializer;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public DeclarationChangeService(EnvironmentRepository environmentRepository, ProjectRepository projectRepository,
                                    GitWriteService gitWriteService, GitProviderRegistry gitProviderRegistry,
                                    YamlEntitySerializer serializer, AuditService auditService, ObjectMapper objectMapper) {
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.gitWriteService = gitWriteService;
        this.gitProviderRegistry = gitProviderRegistry;
        this.serializer = serializer;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** The declaration file's rendered content (canonical YAML). */
    public String render(ParsedEntity desired) {
        return serializer.toYaml(desired);
    }

    /**
     * Proposes {@code desired} as the environment's declaration file.
     *
     * @throws StaleBaseException when the file changed between the read and the write
     */
    public ChangeProposalResult propose(UUID environmentId, ParsedEntity desired, String summary, String actorPrincipalId) {
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
        ProjectEntity project = projectRepository.findById(environment.getProjectId())
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + environment.getProjectId()));
        String path = desired.filePath();
        String key = DefinitionKinds.forPath(path).map(k -> k.key()).orElse("declaration");
        String content = render(desired);
        GitRepoRef repo = GitRefs.repo(project);
        Optional<GitFileContent> current = gitProviderRegistry.forProvider(GitRefs.provider(project))
                .getFileContent(repo, path, environment.getBranchName());
        if (current.isPresent() && content.equals(current.get().content())) {
            // Already declared exactly so: nothing to commit.
            return new ChangeProposalResult.DirectCommit(null, current.get().contentSha());
        }
        String base = current.map(GitFileContent::contentSha).orElse(null);
        GitRef target = GitRefs.of(project, environment, path);
        UUID correlationId = UUID.randomUUID();
        GitWriteService.WriteResult result = gitWriteService.proposeChange(new GitWriteService.ProposeChangeCommand(
                target, content, base, GitRefs.protectedWrites(project, environment), summary + " via platform UI", correlationId));
        return switch (result) {
            case GitWriteService.DirectCommitResult direct -> {
                auditService.record(ActorType.USER, actorPrincipalId, key + ".change.committed", key, environmentId, null,
                        objectMapper.valueToTree(Map.of("path", path, "yaml", content)), direct.newCommitSha(), correlationId,
                        project.getOrganizationId(), project.getId(), environmentId);
                yield new ChangeProposalResult.DirectCommit(direct.newCommitSha(), direct.newBlobSha());
            }
            case GitWriteService.PullRequestResult pr -> {
                auditService.record(ActorType.USER, actorPrincipalId, key + ".change.proposed_pr", key, environmentId, null,
                        objectMapper.valueToTree(Map.of("path", path, "yaml", content, "prUrl", pr.prUrl())), null, correlationId,
                        project.getOrganizationId(), project.getId(), environmentId);
                yield new ChangeProposalResult.PullRequest(pr.prNumber(), pr.prUrl(), pr.branchName());
            }
            case GitWriteService.StaleBaseResult stale -> throw new StaleBaseException(stale.currentBlobSha(), stale.yourBaseSha());
        };
    }

    /** The pull request url of a proposed (not yet applied) change, or null when the change was applied. */
    public static String pendingPrUrl(ChangeProposalResult result) {
        return result instanceof ChangeProposalResult.PullRequest pr ? pr.prUrl() : null;
    }
}
