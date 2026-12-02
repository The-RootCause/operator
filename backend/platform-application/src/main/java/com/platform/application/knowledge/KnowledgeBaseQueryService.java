package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.platform.application.agent.AgentQueryService;
import com.platform.application.tool.ToolQueryService;
import com.platform.domain.integration.RetrievalSettings;
import com.platform.persistence.jpa.entity.KbDocumentEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.VectorDatabaseConnectionEntity;
import com.platform.persistence.jpa.repository.KbDocumentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import com.platform.persistence.jpa.repository.VectorDatabaseConnectionRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only service over the git-backed {@code knowledge_bases} row and its Postgres-only
 * {@code kb_sources}/{@code kb_documents} ingestion-status children. Follows the same
 * thin-pass-through shape as {@link AgentQueryService}/{@link ToolQueryService}. Writes
 * (create/edit/delete of the KB definition, source CRUD, and the real reindex/ingestion pass) live
 * in {@code com.platform.application.gitwrite.KnowledgeBaseDefinitionWriter} and
 * {@code com.platform.application.knowledge}'s {@code KbSourceService}/{@code
 * KnowledgeIngestionService} respectively — kept out of this class so its read/list/get shape stays
 * as simple as {@code AgentQueryService}'s.
 */
@Service
public class KnowledgeBaseQueryService {

    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KbSourceRepository kbSourceRepository;
    private final KbDocumentRepository kbDocumentRepository;
    private final RerankerConnectionRepository rerankerConnectionRepository;
    private final VectorDatabaseConnectionRepository vectorDatabaseConnectionRepository;

    public KnowledgeBaseQueryService(
            KnowledgeBaseRepository knowledgeBaseRepository,
            KbSourceRepository kbSourceRepository,
            KbDocumentRepository kbDocumentRepository,
            RerankerConnectionRepository rerankerConnectionRepository,
            VectorDatabaseConnectionRepository vectorDatabaseConnectionRepository) {
        this.vectorDatabaseConnectionRepository = vectorDatabaseConnectionRepository;
        this.rerankerConnectionRepository = rerankerConnectionRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.kbSourceRepository = kbSourceRepository;
        this.kbDocumentRepository = kbDocumentRepository;
    }

    public List<KnowledgeBaseSummary> listByEnvironment(UUID environmentId) {
        return knowledgeBaseRepository.findByEnvironmentId(environmentId).stream()
                .map(this::toSummary)
                .toList();
    }

    public Optional<KnowledgeBaseDetail> get(UUID environmentId, UUID kbId) {
        return knowledgeBaseRepository.findById(kbId)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(this::toDetail);
    }

    /**
     * The environment's knowledge base (an environment has at most one; if legacy data holds more,
     * the oldest by {@code updatedAt} is canonical), or empty when none has been created yet.
     * Strictly read-only: creating a knowledge base is an explicit action
     * ({@code POST /api/v1/environments/{envId}/knowledge-bases}), never a side effect of a read.
     */
    public Optional<KnowledgeBaseDetail> findForEnvironment(UUID environmentId) {
        List<KnowledgeBaseEntity> kbs = knowledgeBaseRepository.findByEnvironmentId(environmentId);
        return kbs.isEmpty() ? Optional.empty() : Optional.of(toDetail(oldest(kbs)));
    }

    /** The canonical KB among several (oldest {@code updatedAt}, then id) — shared with the create path's one-per-environment check. */
    public static KnowledgeBaseEntity oldest(List<KnowledgeBaseEntity> kbs) {
        return kbs.stream()
                .min(Comparator
                        .comparing((KnowledgeBaseEntity kb) -> kb.getUpdatedAt() == null ? Instant.EPOCH : kb.getUpdatedAt())
                        .thenComparing(kb -> kb.getId().toString()))
                .orElseThrow();
    }

    private KnowledgeBaseSummary toSummary(KnowledgeBaseEntity entity) {
        int sourceCount = kbSourceRepository.findByKnowledgeBaseId(entity.getId()).size();
        return new KnowledgeBaseSummary(
                entity.getId(), entity.getSlug(), entity.getSlug(),
                entity.getSyncStatus().name(), entity.getSourceCommitSha(), entity.getSourceBlobSha(),
                entity.getUpdatedAt(), sourceCount,
                entity.getEmbeddingModelConfigId(), entity.getLastRefreshedAt(), entity.getEmbeddingDimension(),
                entity.getVectorDatabaseId(), vectorDatabaseName(entity), retrievalView(entity), entity.isNeedsReindex());
    }

    private KnowledgeBaseDetail toDetail(KnowledgeBaseEntity entity) {
        List<KbSourceView> sources = kbSourceRepository.findByKnowledgeBaseId(entity.getId()).stream()
                .map(this::toSourceView)
                .toList();
        return new KnowledgeBaseDetail(
                entity.getId(), entity.getSlug(), entity.getSyncStatus().name(), entity.getSourceCommitSha(),
                entity.getSourceBlobSha(), entity.getEmbeddingModelConfigId(), entity.getChunkingConfig(), entity.getUpdatedAt(),
                entity.getLastRefreshedAt(), entity.getEmbeddingDimension(), sources,
                entity.getVectorDatabaseId(), vectorDatabaseName(entity), retrievalView(entity), entity.isNeedsReindex());
    }

    /** Name of the KB's vector database connection; "Postgres pgvector (built-in)" when none. */
    String vectorDatabaseName(KnowledgeBaseEntity entity) {
        if (entity.getVectorDatabaseId() == null) {
            return "Postgres pgvector (built-in)";
        }
        return vectorDatabaseConnectionRepository == null ? null : vectorDatabaseConnectionRepository.findById(entity.getVectorDatabaseId())
                .map(VectorDatabaseConnectionEntity::getName).orElse(null);
    }

    KnowledgeBaseDetail.RetrievalView retrievalView(KnowledgeBaseEntity entity) {
        RetrievalSettings s = RetrievalSettingsResolver.resolve(
                entity.getRetrievalConfig(), entity.getChunkingConfig(), null,
                id -> rerankerConnectionRepository == null ? null : rerankerConnectionRepository.findById(id)
                        .map(r -> new RetrievalSettingsResolver.RerankerDefaults(
                                r.getCandidates(), r.getKeepTop(), r.getMinScore()))
                        .orElse(null));
        boolean hybridSupported = entity.getVectorDatabaseId() == null || (vectorDatabaseConnectionRepository != null
                && vectorDatabaseConnectionRepository.findById(entity.getVectorDatabaseId())
                .map(v -> "PGVECTOR".equals(v.getProvider())).orElse(false));
        return new KnowledgeBaseDetail.RetrievalView(s.topK(), s.minScore(), s.rerankerId(), s.rerankCandidates(), s.rerankKeepTop(),
                s.rerankMinScore(), s.mode(), s.minRelevance(), s.llmRerankModelConfigId(), s.keywordLanguage(), s.weakHitThreshold(), hybridSupported,
                entity.getRetrievalConfig() == null ? JsonNodeFactory.instance.objectNode()
                        : entity.getRetrievalConfig());
    }

    private KbSourceView toSourceView(KbSourceEntity source) {
        List<KbDocumentEntity> documents = kbDocumentRepository.findByKbSourceId(source.getId());
        int ready = 0;
        int pending = 0;
        int failed = 0;
        for (KbDocumentEntity document : documents) {
            switch (document.getStatus()) {
                case "READY" -> ready++;
                case "PENDING" -> pending++;
                case "FAILED" -> failed++;
                default -> { /* e.g. EMBEDDING: counted in documentCount only */ }
            }
        }
        return new KbSourceView(source.getId(), source.getSourceType(), source.getUri(), documents.size(), ready, pending, failed);
    }
}
