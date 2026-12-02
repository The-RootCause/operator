package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.definition.DefinitionTypeRegistry;
import com.platform.application.gitless.DefinitionDocuments;
import com.platform.application.gitless.GitlessRepositoryAdapter;
import com.platform.application.gitless.GitlessRepositoryService;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.SyncConflictEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The write side of the gitless merge engine: applies a {@link GitlessDiffResult} to the target
 * environment's virtual repository — merged documents rendered back to files with the same
 * serializer a UI edit uses — and then syncs the target's index from the changed files exactly as a
 * git push is synced. See {@link GitlessDiffService} for how the diff is computed.
 *
 * <p><b>All-or-nothing</b>: an unresolved CONFLICT (after the stored resolutions,
 * {@link GitlessConflictService}) returns {@link GitlessMergeConflict} and writes no file (the
 * conflict rows are persisted so they can be resolved); a clean diff is applied in one transaction.
 *
 * <p><b>Relations are document fields</b>: an agent's {@code tools} / {@code knowledge_bases} /
 * {@code subagents} and a KB's {@code sources} merge per entry; the sync reconciles the join rows
 * from the merged files. Every changed relation set is reported as a {@link RelationChange} (audit
 * row); an entry naming a definition the target does not have is kept in the document (as in git,
 * it resolves once that definition exists) and reported as {@code unapplied}.
 *
 * <p><b>Safety guard</b>: an environment's main agent is non-deletable; a delete-propagation that
 * would remove it becomes a CONFLICT that can only be resolved by keeping the target's agent.
 */
@Service
public class GitlessMergeService {

    public static final String AUDIT_TOOL_GRANTS = "AgentToolGrants";
    public static final String AUDIT_KB_LINKS = "AgentKnowledgeBaseLinks";
    public static final String AUDIT_SUBAGENT_EDGES = "AgentSubagentEdges";
    public static final String AUDIT_KB_SOURCES = "KnowledgeBaseSources";

    private final GitlessDiffService gitlessDiffService;
    private final GitlessConflictService gitlessConflictService;
    private final EnvironmentRepository environmentRepository;
    private final GitlessRepositoryService repositories;
    private final DefinitionDocuments documents;
    private final DefinitionTypeRegistry definitionTypes;
    private final ObjectMapper objectMapper;

    public GitlessMergeService(GitlessDiffService gitlessDiffService, GitlessConflictService gitlessConflictService,
                               EnvironmentRepository environmentRepository, GitlessRepositoryService repositories,
                               DefinitionDocuments documents, DefinitionTypeRegistry definitionTypes, ObjectMapper objectMapper) {
        this.gitlessDiffService = gitlessDiffService;
        this.gitlessConflictService = gitlessConflictService;
        this.environmentRepository = environmentRepository;
        this.repositories = repositories;
        this.documents = documents;
        this.definitionTypes = definitionTypes;
        this.objectMapper = objectMapper;
    }

    public sealed interface GitlessMergeOutcome permits GitlessMergeSucceeded, GitlessMergeConflict {
    }

    public record GitlessMergeSucceeded(List<String> mergedEntities, List<RelationChange> relationChanges)
            implements GitlessMergeOutcome {
    }

    /**
     * One owner's relation set changed by a merge, for the audit log.
     *
     * @param auditEntityType {@code AgentToolGrants} / {@code AgentKnowledgeBaseLinks} /
     *                        {@code AgentSubagentEdges} / {@code KnowledgeBaseSources}
     * @param before          entries before the merge (document form, keyed by slug / source key)
     * @param after           entries after the merge
     * @param unapplied       entries naming a definition the target does not have (kept in the file)
     */
    public record RelationChange(String auditEntityType, UUID ownerId, String ownerSlug,
                                 Map<String, Object> before, Map<String, Object> after, List<String> unapplied) {
    }

    public record GitlessMergeConflict(List<String> conflictingEntities) implements GitlessMergeOutcome {
    }

    /**
     * What a merge would do right now: the effective diff (stored resolutions applied) and how far
     * the two sides have moved apart since their merge base ({@code aheadBy}: definitions the source
     * changed, {@code behindBy}: definitions the target changed; see
     * {@link GitlessDiffService.Divergence}).
     */
    public record GitlessPreview(GitlessDiffResult diff, int aheadBy, int behindBy, List<SyncConflictEntity> appliedResolutions) {

        /** Both sides changed something since the merge base (git's meaning; not the same as a conflict). */
        public boolean diverged() {
            return aheadBy > 0 && behindBy > 0;
        }
    }

    /** Read side of a merge, but it records the current conflicts (for the conflicts view), hence transactional. */
    @Transactional
    public GitlessPreview preview(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        GitlessDiffService.ForkRelationship rel = gitlessDiffService.resolveForkRelationship(sourceEnvironmentId, targetEnvironmentId);
        GitlessConflictService.Plan plan = plan(rel, targetEnvironmentId);
        // Counted against the merge base on each side, not from a reverse diff: a reverse diff drops
        // conflicting and already-converged definitions, so a target that changed the same definition
        // as the source reported behindBy 0.
        GitlessDiffService.Divergence divergence = gitlessDiffService.divergence(rel);
        return new GitlessPreview(plan.diff(), divergence.aheadBy(), divergence.behindBy(), plan.appliedResolutions());
    }

    @Transactional
    public GitlessMergeOutcome merge(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        GitlessDiffService.ForkRelationship rel = gitlessDiffService.resolveForkRelationship(sourceEnvironmentId, targetEnvironmentId);
        GitlessConflictService.Plan plan = plan(rel, targetEnvironmentId);
        GitlessDiffResult diff = plan.diff();
        if (diff.hasConflicts()) {
            return new GitlessMergeConflict(diff.entries().stream()
                    .filter(e -> e.action() == GitlessDiffAction.CONFLICT).map(GitlessDiffService::describe).toList());
        }

        Map<String, DefinitionDocuments.Definition> before = repositories.definitions(targetEnvironmentId);
        Map<String, UUID> idsBefore = definitionTypes.idsByPath(targetEnvironmentId);
        Set<String> changed = apply(diff, targetEnvironmentId, before);
        repositories.index(targetEnvironmentId, changed);
        Map<String, DefinitionDocuments.Definition> after = repositories.definitions(targetEnvironmentId);
        List<RelationChange> relationChanges = relationChanges(changed, before, after, idsBefore,
                definitionTypes.idsByPath(targetEnvironmentId));

        gitlessDiffService.advanceMergeBase(rel);
        gitlessConflictService.markMerged(sourceEnvironmentId, targetEnvironmentId, plan.appliedResolutions());
        return new GitlessMergeSucceeded(diff.entries().stream().map(GitlessDiffService::describe).toList(), relationChanges);
    }

    private GitlessConflictService.Plan plan(GitlessDiffService.ForkRelationship rel, UUID targetEnvironmentId) {
        EnvironmentEntity targetEnvironment = environmentRepository.findById(targetEnvironmentId)
                .orElseThrow(() -> new NoSuchElementException("No environment " + targetEnvironmentId));
        GitlessDiffResult raw = protectMainAgent(gitlessDiffService.diff(rel), targetEnvironment.getMainAgentId());
        List<GitlessEntityDiff> conflicts = raw.entries().stream().filter(e -> e.action() == GitlessDiffAction.CONFLICT).toList();
        gitlessConflictService.record(rel.sourceEnvironmentId(), rel.targetEnvironmentId(), conflicts, targetEnvironment.getMainAgentId());
        return gitlessConflictService.applyResolutions(raw);
    }

    /** Downgrades a DELETED entry of the target's own main agent into a whole-definition CONFLICT. */
    private GitlessDiffResult protectMainAgent(GitlessDiffResult diff, UUID mainAgentId) {
        if (mainAgentId == null) {
            return diff;
        }
        List<GitlessEntityDiff> rewritten = new ArrayList<>();
        for (GitlessEntityDiff e : diff.entries()) {
            boolean deletesMainAgent = DefinitionKinds.AGENT.snapshotType().equals(e.entityType())
                    && e.action() == GitlessDiffAction.DELETED && mainAgentId.equals(e.targetEntityId());
            rewritten.add(deletesMainAgent
                    ? new GitlessEntityDiff(e.entityType(), GitlessDiffAction.CONFLICT, e.slug(), e.targetEntityId(), e.sourceEntityId(),
                            e.baseContent(), e.targetContent(), e.sourceContent(), null,
                            List.of(new GitlessFieldMerge.FieldConflict(GitlessFieldMerge.WHOLE_ENTITY, GitlessFieldMerge.WHOLE_ENTITY, null,
                                    e.baseContent() == null ? MissingNode.getInstance() : e.baseContent(),
                                    MissingNode.getInstance(),
                                    e.targetContent() == null ? MissingNode.getInstance() : e.targetContent())))
                    : e);
        }
        return new GitlessDiffResult(diff.sourceEnvironmentId(), diff.targetEnvironmentId(), rewritten);
    }

    /**
     * Writes every entry into the target's files: the merged (or source) document rendered with the
     * target's id when it has the definition, the source's otherwise; a delete removes every file of
     * the definition. Returns the changed primary paths.
     */
    private Set<String> apply(GitlessDiffResult diff, UUID targetEnvironmentId, Map<String, DefinitionDocuments.Definition> before) {
        GitlessRepositoryAdapter repository = repositories.repository();
        Map<String, String> targetFiles = repositories.files(targetEnvironmentId);
        Map<String, DefinitionDocuments.Definition> source = repositories.definitions(diff.sourceEnvironmentId());
        Set<String> changed = new LinkedHashSet<>();
        for (GitlessEntityDiff e : diff.entries()) {
            String path = e.path();
            List<String> existingFiles = DefinitionDocuments.filesOf(path, targetFiles);
            if (e.action() == GitlessDiffAction.DELETED) {
                existingFiles.forEach(p -> repository.remove(targetEnvironmentId, p));
                changed.add(path);
                continue;
            }
            JsonNode content = e.mergedContent() != null ? e.mergedContent() : e.sourceContent();
            if (content == null) {
                throw new IllegalStateException("No content to apply for " + GitlessDiffService.describe(e));
            }
            String id = before.containsKey(path) ? before.get(path).id()
                    : source.containsKey(path) ? source.get(path).id() : null;
            Map<String, String> files = documents.render(path, content, id);
            files.forEach((p, text) -> repository.put(targetEnvironmentId, p, text));
            existingFiles.stream().filter(p -> !files.containsKey(p)).forEach(p -> repository.remove(targetEnvironmentId, p));
            changed.add(path);
        }
        return changed;
    }

    /** Relation sets (agent tools / knowledge bases / subagents, KB sources) the merge changed, per owner. */
    private List<RelationChange> relationChanges(Set<String> changed, Map<String, DefinitionDocuments.Definition> before,
                                                 Map<String, DefinitionDocuments.Definition> after,
                                                 Map<String, UUID> idsBefore, Map<String, UUID> idsAfter) {
        Set<String> toolSlugs = slugs(after, DefinitionKinds.TOOL);
        Set<String> kbSlugs = slugs(after, DefinitionKinds.KNOWLEDGE_BASE);
        Set<String> agentSlugs = slugs(after, DefinitionKinds.AGENT);
        List<RelationChange> out = new ArrayList<>();
        for (String path : changed) {
            DefinitionKind kind = DefinitionKinds.forPath(path).orElseThrow();
            UUID ownerId = idsAfter.getOrDefault(path, idsBefore.get(path));
            String slug = kind.slugOf(path);
            if (DefinitionKinds.AGENT.equals(kind)) {
                relation(out, AUDIT_TOOL_GRANTS, "tools", toolSlugs, path, slug, ownerId, before, after);
                relation(out, AUDIT_KB_LINKS, "knowledge_bases", kbSlugs, path, slug, ownerId, before, after);
                relation(out, AUDIT_SUBAGENT_EDGES, "subagents", agentSlugs, path, slug, ownerId, before, after);
            } else if (DefinitionKinds.KNOWLEDGE_BASE.equals(kind)) {
                relation(out, AUDIT_KB_SOURCES, "sources", null, path, slug, ownerId, before, after);
            }
        }
        return out;
    }

    private void relation(List<RelationChange> out, String auditType, String field, Set<String> resolvable, String path, String slug,
                          UUID ownerId, Map<String, DefinitionDocuments.Definition> before,
                          Map<String, DefinitionDocuments.Definition> after) {
        Map<String, Object> b = entries(before.get(path), field);
        Map<String, Object> a = entries(after.get(path), field);
        List<String> unapplied = resolvable == null ? List.of()
                : a.keySet().stream().filter(k -> !resolvable.contains(k)).sorted().toList();
        if (!Objects.equals(b, a) || !unapplied.isEmpty()) {
            out.add(new RelationChange(auditType, ownerId, slug, b, a, unapplied));
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> entries(DefinitionDocuments.Definition definition, String field) {
        Map<String, Object> out = new TreeMap<>();
        if (definition == null || !(definition.document().get(field) instanceof ObjectNode obj)) {
            return out;
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = obj.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            out.put(e.getKey(), objectMapper.convertValue(e.getValue(), Object.class));
        }
        return out;
    }

    private static Set<String> slugs(Map<String, DefinitionDocuments.Definition> definitions, DefinitionKind kind) {
        return definitions.values().stream().filter(d -> d.kind().equals(kind)).map(DefinitionDocuments.Definition::slug)
                .collect(Collectors.toSet());
    }
}
