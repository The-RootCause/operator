package com.platform.application.knowledge;

import com.platform.langchain4j.integration.StoreMode;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * Removes the vectors of a deleted KB source / deleted KB from whichever store the KB uses, via
 * {@link KbVectorRemoval} (see there for the per-store strategy). Used by source delete
 * ({@link KbSourceService#delete}), the gitless merge's source sync and KB delete, and
 * {@code KnowledgeBaseDefinitionWriter.deleteKnowledgeBase}.
 *
 * <p>Inside a transaction the removal runs <b>after commit</b>, so a rolled-back delete never loses
 * vectors of a source that still exists. Best effort: a failure is logged and never fails the
 * caller. When a source's vectors could not be removed (store unreachable, or Vespa, which can't
 * delete by filter or id), the KB is marked {@code needsReindex}; reindex purges orphans
 * ({@code KnowledgeIngestionService}), and retrieval drops matches of deleted sources in any case
 * ({@link KnowledgeRetrievalService#liveSourcesOnly}).
 */
@Service
public class KnowledgeVectorCleanupService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeVectorCleanupService.class);

    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final JdbcTemplate jdbcTemplate;
    /** REQUIRES_NEW: after commit, the finished transaction's resources are still bound to the thread. */
    private final TransactionTemplate newTransaction;

    public KnowledgeVectorCleanupService(KnowledgeRetrievalService knowledgeRetrievalService,
                                         KnowledgeBaseRepository knowledgeBaseRepository, JdbcTemplate jdbcTemplate,
                                         PlatformTransactionManager transactionManager) {
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** A source row was (or is being) deleted: remove its vectors, after commit when in a transaction. */
    public void sourceDeleted(KnowledgeBaseEntity kb, UUID sourceId) {
        afterCommit(() -> {
            KbVectorRemoval.Outcome outcome = removeSourceVectors(kb, sourceId);
            if (!outcome.removed()) {
                log.warn("Vectors of deleted source {} in knowledge base {} could not be removed ({}); marking it for reindex",
                        sourceId, kb.getId(), outcome);
                knowledgeBaseRepository.findById(kb.getId()).ifPresent(current -> {
                    current.setNeedsReindex(true);
                    knowledgeBaseRepository.save(current);
                });
            }
        });
    }

    /** A KB row was (or is being) deleted: drop its built-in table, or remove its vectors from the shared collection. */
    public void knowledgeBaseDeleted(KnowledgeBaseEntity kb) {
        afterCommit(() -> {
            if (kb.getVectorDatabaseId() == null) {
                dropBuiltInTable(kb);
            } else {
                removeSharedCollectionVectors(kb);
            }
        });
    }

    /** Synchronous removal of one source's vectors. Never throws. */
    public KbVectorRemoval.Outcome removeSourceVectors(KnowledgeBaseEntity kb, UUID sourceId) {
        if (!hasIndex(kb)) {
            return KbVectorRemoval.Outcome.REMOVED; // never indexed: nothing to remove
        }
        try {
            return KbVectorRemoval.remove(knowledgeRetrievalService.storeFor(kb, 0, StoreMode.READ),
                    KbVectorRemoval.sourceFilter(kb, sourceId), kb.getEmbeddingDimension());
        } catch (RuntimeException e) {
            log.warn("Could not open the vector store of knowledge base {} to remove source {}: {}", kb.getId(), sourceId, e.getMessage());
            return KbVectorRemoval.Outcome.FAILED;
        }
    }

    /** All of a KB's vectors in its shared vector database collection ({@code knowledgeBaseId} filter). Never throws. */
    public KbVectorRemoval.Outcome removeSharedCollectionVectors(KnowledgeBaseEntity kb) {
        if (kb.getVectorDatabaseId() == null || !hasIndex(kb)) {
            return KbVectorRemoval.Outcome.REMOVED;
        }
        try {
            KbVectorRemoval.Outcome outcome = KbVectorRemoval.remove(knowledgeRetrievalService.storeFor(kb, 0, StoreMode.READ),
                    KnowledgeRetrievalService.kbFilter(kb), kb.getEmbeddingDimension());
            if (!outcome.removed()) {
                log.warn("Vectors of knowledge base {} could not be removed from its vector database ({})", kb.getId(), outcome);
            }
            return outcome;
        } catch (RuntimeException e) {
            log.warn("Could not remove the vectors of knowledge base {} from its vector database: {}", kb.getId(), e.getMessage());
            return KbVectorRemoval.Outcome.FAILED;
        }
    }

    private void dropBuiltInTable(KnowledgeBaseEntity kb) {
        String table = kb.getVectorStoreRef();
        if (table == null || !KbVectorRemoval.BUILT_IN_TABLE.matcher(table).matches()) {
            return;
        }
        try {
            jdbcTemplate.execute("DROP TABLE IF EXISTS " + table);
        } catch (RuntimeException e) {
            log.warn("Could not drop vector table {} of knowledge base {}: {}", table, kb.getId(), e.getMessage());
        }
    }

    /** Whether the KB may have vectors in its current store (needsReindex KBs still do). */
    static boolean hasIndex(KnowledgeBaseEntity kb) {
        if (kb.getVectorDatabaseId() == null) {
            return kb.getVectorStoreRef() != null && !kb.getVectorStoreRef().isBlank();
        }
        return kb.getLastRefreshedAt() != null;
    }

    private void afterCommit(Runnable action) {
        Runnable safe = () -> {
            try {
                action.run();
            } catch (RuntimeException e) {
                log.warn("Knowledge vector cleanup failed: {}", e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    // Its own transaction: writes here (needsReindex, DROP TABLE) would otherwise run
                    // on the committed transaction's still-bound connection and never commit.
                    try {
                        newTransaction.executeWithoutResult(status -> safe.run());
                    } catch (RuntimeException e) {
                        log.warn("Knowledge vector cleanup failed: {}", e.getMessage());
                    }
                }
            });
        } else {
            safe.run();
        }
    }
}
