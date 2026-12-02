package com.platform.application.environment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.integration.ConflictException;
import com.platform.application.knowledge.KbUploadStorageService;
import com.platform.application.knowledge.KbVectorRemoval;
import com.platform.application.knowledge.KnowledgeRetrievalService;
import com.platform.langchain4j.integration.StoreMode;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import dev.langchain4j.store.embedding.filter.Filter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Deletes a non-default environment: {@code DELETE /api/v1/environments/{envId}}.
 *
 * <ul>
 *   <li><b>Refused</b> for the project's default environment ({@code DEFAULT_ENVIRONMENT}, 409), and
 *       for an environment other environments were forked from ({@code HAS_FORKS}, 409 with the forks
 *       in {@code usedBy}) unless {@code confirmForks} — those forks then keep their content but lose
 *       their merge link to it (their lineage is cleared, their fork snapshots cascade away).</li>
 *   <li><b>Rows</b>: the {@code environments} row is deleted; every environment-scoped table
 *       (agents/tools/KBs and their join rows and sources, variables, state declarations,
 *       webhooks, traffic splits in both directions, fork snapshots, sync/merge conflicts,
 *       conversations, model-connection enablement) references it {@code ON DELETE CASCADE}
 *       (V1/V4/V5_1), so the database removes them in the same transaction.</li>
 *   <li><b>Vectors</b> (best effort, before the rows go, while the KB's per-environment vector
 *       database credentials still resolve): a KB in a shared vector database collection has its
 *       vectors removed by its {@code knowledgeBaseId} filter; the built-in pgvector store's
 *       per-KB table is dropped. Uploaded source files are removed after the delete. A failure is
 *       logged, never blocks the delete.</li>
 *   <li><b>Git</b>: a git-backed environment's branch is left alone — the branch is the user's
 *       history in their own repo; only this platform's index of it is removed.</li>
 *   <li><b>Audit</b>: one {@code DELETE ENVIRONMENT} row, org/project resolved from the project.</li>
 * </ul>
 */
@Service
public class EnvironmentDeletionService {

    private static final Logger log = LoggerFactory.getLogger(EnvironmentDeletionService.class);

    /** The only table names {@code KnowledgeRetrievalService} ever generates for the built-in store. */
    private static final Pattern BUILT_IN_TABLE = KbVectorRemoval.BUILT_IN_TABLE;

    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AgentRepository agentRepository;
    private final ToolRepository toolRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final KbUploadStorageService kbUploadStorageService;
    private final AuditService auditService;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public EnvironmentDeletionService(
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            AgentRepository agentRepository,
            ToolRepository toolRepository,
            KnowledgeBaseRepository knowledgeBaseRepository,
            KnowledgeRetrievalService knowledgeRetrievalService,
            KbUploadStorageService kbUploadStorageService,
            AuditService auditService,
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate) {
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.agentRepository = agentRepository;
        this.toolRepository = toolRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.kbUploadStorageService = kbUploadStorageService;
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    /** One environment forked from the one being deleted ({@code usedBy} of a {@code HAS_FORKS} refusal). */
    public record ForkRef(UUID id, String name, String branchName) {
    }

    public void delete(UUID environmentId, boolean confirmForks, String actorPrincipalId) {
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
        if (environment.isDefault()) {
            throw new ConflictException("DEFAULT_ENVIRONMENT",
                    "The project's default environment can't be deleted.", List.of());
        }
        List<ForkRef> forks = environmentRepository.findByForkedFromEnvironmentId(environmentId).stream()
                .map(e -> new ForkRef(e.getId(), e.getName(), e.getBranchName()))
                .toList();
        if (!forks.isEmpty() && !confirmForks) {
            throw new ConflictException("HAS_FORKS",
                    forks.size() + (forks.size() == 1 ? " environment was" : " environments were")
                            + " forked from " + environment.getName()
                            + ". Confirm to delete it anyway; the forks keep their content but can't merge with it any more.",
                    forks);
        }
        ProjectEntity project = projectRepository.findById(environment.getProjectId())
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + environment.getProjectId()));

        List<KnowledgeBaseEntity> knowledgeBases = knowledgeBaseRepository.findByEnvironmentId(environmentId);
        ObjectNode before = objectMapper.createObjectNode();
        before.put("name", environment.getName());
        before.put("branchName", environment.getBranchName());
        before.put("agents", agentRepository.findByEnvironmentId(environmentId).size());
        before.put("tools", toolRepository.findByEnvironmentId(environmentId).size());
        before.put("knowledgeBases", knowledgeBases.size());
        if (environment.getForkedFromEnvironmentId() != null) {
            before.put("forkedFromEnvironmentId", environment.getForkedFromEnvironmentId().toString());
        }
        if (!forks.isEmpty()) {
            before.set("forks", objectMapper.valueToTree(forks.stream().map(f -> Map.of("id", f.id().toString(), "name", f.name())).toList()));
        }

        // Shared-collection vectors first: resolving the KB's vector database needs this
        // environment's credential variables, which the delete removes.
        knowledgeBases.forEach(this::removeSharedCollectionVectors);

        transactionTemplate.executeWithoutResult(status -> {
            environmentRepository.delete(environment);
            environmentRepository.flush();
            auditService.record(
                    ActorType.USER,
                    actorPrincipalId,
                    "DELETE",
                    "ENVIRONMENT",
                    environmentId,
                    before,
                    null,
                    null,
                    null,
                    project.getOrganizationId(),
                    project.getId(),
                    environmentId);
        });

        for (KnowledgeBaseEntity kb : knowledgeBases) {
            dropBuiltInTable(kb);
            kbUploadStorageService.deleteKnowledgeBaseFiles(kb.getId());
        }
    }

    private void removeSharedCollectionVectors(KnowledgeBaseEntity kb) {
        // needsReindex KBs still hold vectors, so only a never-indexed KB is skipped.
        if (kb.getVectorDatabaseId() == null || kb.getLastRefreshedAt() == null) {
            return;
        }
        try {
            // Same routine as source/KB delete: native filtered delete, else remove-by-ids.
            Filter filter = KnowledgeRetrievalService.kbFilter(kb);
            KbVectorRemoval.Outcome outcome = KbVectorRemoval.remove(
                    knowledgeRetrievalService.storeFor(kb, 0, StoreMode.READ), filter, kb.getEmbeddingDimension());
            if (!outcome.removed()) {
                log.warn("Vectors of knowledge base {} could not be removed from its vector database (environment delete): {}",
                        kb.getId(), outcome);
            }
        } catch (RuntimeException e) {
            log.warn("Could not remove the vectors of knowledge base {} from its vector database (environment delete): {}",
                    kb.getId(), e.getMessage());
        }
    }

    private void dropBuiltInTable(KnowledgeBaseEntity kb) {
        String table = kb.getVectorStoreRef();
        if (kb.getVectorDatabaseId() != null || table == null || !BUILT_IN_TABLE.matcher(table).matches()) {
            return;
        }
        try {
            jdbcTemplate.execute("DROP TABLE IF EXISTS " + table);
        } catch (RuntimeException e) {
            log.warn("Could not drop vector table {} of knowledge base {}: {}", table, kb.getId(), e.getMessage());
        }
    }
}
