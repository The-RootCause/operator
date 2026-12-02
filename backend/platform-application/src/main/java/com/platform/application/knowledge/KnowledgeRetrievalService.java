package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.connections.reranker.RerankerService;
import com.platform.application.connections.vectordb.VectorDatabaseService;
import com.platform.application.modelconfig.UtilityChatModelService;
import com.platform.domain.integration.RetrievalSettings;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.integration.EmbeddingStoreFactory;
import com.platform.langchain4j.integration.ScoringModelFactory;
import com.platform.langchain4j.integration.StoreMode;
import com.platform.langchain4j.retrieval.KeywordSearch;
import com.platform.langchain4j.retrieval.KnowledgeRetrieverFactory;
import com.platform.langchain4j.retrieval.LlmListwiseScoringModel;
import com.platform.langchain4j.runtime.RetrievalRuntimeOptions;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The one place that turns a KB row (+ optional agent grant override) into live LangChain4j
 * retrieval objects, shared by ingestion, the chat runtime, KB test-query and the reranker draft
 * test, so all of them hit the same store/collection with the same settings:
 * <ul>
 *   <li>{@link #storeFor} — the KB's {@code EmbeddingStore}: its vector database's collection for the
 *       KB's environment (credential resolved there), or — {@code vectorDatabaseId} null — the
 *       built-in pgvector table {@code vectorStoreRef}</li>
 *   <li>{@link #settings} — {@link RetrievalSettingsResolver} (agent → KB → reranker defaults → defaults)</li>
 *   <li>{@link #retriever} — vector retriever (scoped to the KB via {@link #kbFilter} in shared
 *       collections), wrapped with {@code ReRankingContentAggregator} when a reranker applies</li>
 *   <li>{@link #keywordSearch} — the hybrid-mode keyword retriever, Postgres stores only (built-in
 *       pgvector and external pgvector connections); every other store keeps vector-only retrieval</li>
 *   <li>{@link #scoringModel(RetrievalSettings, UUID)} — the re-ranker: a connection re-ranker or an
 *       LLM listwise re-ranker ({@code llmRerankModelConfigId}); an unusable LLM model = no re-ranking</li>
 *   <li>{@link #liveSourcesOnly} — defence in depth on every retriever: drops matches whose
 *       {@code sourceId} is no longer one of the KB's {@code kb_sources} (a stale vector a store
 *       couldn't delete, see {@link KbVectorRemoval}), so a deleted source is never retrieved</li>
 * </ul>
 */
@Service
public class KnowledgeRetrievalService {

    /** Metadata key every vector carries, so several KBs can share one vector database collection. */
    public static final String KB_METADATA_KEY = "knowledgeBaseId";

    private final VectorDatabaseService vectorDatabases;
    private final RerankerService rerankers;
    private final EmbeddingStoreFactory embeddingStoreFactory;
    private final ScoringModelFactory scoringModelFactory;
    private final KnowledgeRetrieverFactory knowledgeRetrieverFactory;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final EnvironmentRepository environmentRepository;
    private final KbSourceRepository kbSourceRepository;
    /** The LLM re-ranker's chat model (optional; resolved at use — it depends back on retrieval's collaborators). */
    private final ObjectProvider<UtilityChatModelService> utilityChatModels;

    public KnowledgeRetrievalService(@Lazy VectorDatabaseService vectorDatabases, @Lazy RerankerService rerankers,
                                     EmbeddingStoreFactory embeddingStoreFactory, ScoringModelFactory scoringModelFactory,
                                     KnowledgeRetrieverFactory knowledgeRetrieverFactory, KnowledgeBaseRepository knowledgeBaseRepository,
                                     EnvironmentRepository environmentRepository, KbSourceRepository kbSourceRepository,
                                     ObjectProvider<UtilityChatModelService> utilityChatModels) {
        this.utilityChatModels = utilityChatModels;
        this.vectorDatabases = vectorDatabases;
        this.rerankers = rerankers;
        this.embeddingStoreFactory = embeddingStoreFactory;
        this.scoringModelFactory = scoringModelFactory;
        this.knowledgeRetrieverFactory = knowledgeRetrieverFactory;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.environmentRepository = environmentRepository;
        this.kbSourceRepository = kbSourceRepository;
    }

    /**
     * @param dimension the embedding model's dimension (pgvector DDL; checked against the vector
     *                  database index's fixed dimension)
     * @param mode      READ for retrieval; WRITE/REBUILD for ingestion. REBUILD only drops the
     *                  built-in per-KB table — a shared vector database collection is never dropped
     *                  (ingestion removes this KB's vectors by {@link #kbFilter} instead).
     */
    public EmbeddingStore<TextSegment> storeFor(KnowledgeBaseEntity kb, int dimension, StoreMode mode) {
        if (kb.getVectorDatabaseId() == null) {
            ensureVectorStoreRef(kb, mode);
            // Retrieval never runs DDL, so the dimension only has to be a valid positive number there.
            int dim = dimension > 0 ? dimension : kb.getEmbeddingDimension() != null ? kb.getEmbeddingDimension() : 1;
            return embeddingStoreFactory.create(VectorDatabaseSpec.builtIn(), kb.getVectorStoreRef(), dim, mode);
        }
        VectorDatabaseService.ResolvedStore resolved = vectorDatabases.resolveForEnvironment(kb.getVectorDatabaseId(), kb.getEnvironmentId());
        if (mode != StoreMode.READ && dimension > 0 && dimension != resolved.dimensions()) {
            throw new IllegalArgumentException("The knowledge base's embedding model returns " + dimension
                    + " dimensions but the vector database index expects " + resolved.dimensions()
                    + " — use the index's embedding model or a new collection");
        }
        return embeddingStoreFactory.create(resolved.spec(), resolved.collection(), resolved.dimensions(),
                mode == StoreMode.REBUILD ? StoreMode.WRITE : mode);
    }

    /** Scopes searches/deletes to one KB inside a shared vector database collection; null for the built-in per-KB table. */
    public static Filter kbFilter(KnowledgeBaseEntity kb) {
        return kb.getVectorDatabaseId() == null ? null : MetadataFilterBuilder.metadataKey(KB_METADATA_KEY).isEqualTo(kb.getId().toString());
    }

    /** {@link #kbFilter}, unless the KB's vector database can't filter (then the KB should have its own connection). */
    private Filter searchFilter(KnowledgeBaseEntity kb) {
        if (kb.getVectorDatabaseId() == null) {
            return null;
        }
        VectorDatabaseService.ResolvedStore resolved = vectorDatabases.resolveForEnvironment(kb.getVectorDatabaseId(), kb.getEnvironmentId());
        return embeddingStoreFactory.supportsMetadataFilter(resolved.spec().provider()) ? kbFilter(kb) : null;
    }

    public RetrievalSettings settings(KnowledgeBaseEntity kb, JsonNode agentOverride) {
        return RetrievalSettingsResolver.resolve(kb.getRetrievalConfig(), kb.getChunkingConfig(), agentOverride, rerankers::defaults);
    }

    /**
     * Effective settings with the agent's {@code runtime.retrieval} in between: agent grant override
     * &gt; agent runtime &gt; KB (see {@link RetrievalSettingsResolver#withAgentRuntime}).
     */
    public RetrievalSettings settings(KnowledgeBaseEntity kb, JsonNode agentOverride,
                                      RetrievalRuntimeOptions agentRuntime) {
        if (agentRuntime == null) {
            return settings(kb, agentOverride);
        }
        JsonNode kbConfig = RetrievalSettingsResolver.withAgentRuntime(kb.getRetrievalConfig(), agentRuntime.minRelevance(),
                agentRuntime.weakHitThreshold(), agentRuntime.llmRerankModelConfigId());
        return RetrievalSettingsResolver.resolve(kbConfig, kb.getChunkingConfig(), agentOverride, rerankers::defaults);
    }

    /** The reranker's ScoringModel with its credential resolved in {@code environmentId}. */
    public ScoringModel scoringModel(UUID rerankerId, UUID environmentId) {
        return rerankerId == null ? null : scoringModelFactory.create(rerankers.spec(rerankerId, environmentId));
    }

    /**
     * The re-ranker {@code settings} ask for: the connection re-ranker, else the LLM listwise
     * re-ranker on {@code llmRerankModelConfigId} (null when that model isn't usable in the
     * environment — retrieval then simply isn't re-ranked), else null.
     */
    public ScoringModel scoringModel(RetrievalSettings settings, UUID environmentId) {
        if (settings.rerankerId() != null) {
            return scoringModel(settings.rerankerId(), environmentId);
        }
        if (settings.llmRerankModelConfigId() != null) {
            UtilityChatModelService utility = utilityChatModels.getIfAvailable();
            if (utility != null) {
                return utility.chatModel(settings.llmRerankModelConfigId(), environmentId)
                        .map(m -> (ScoringModel) new LlmListwiseScoringModel(m.model(), m.modelName()))
                        .orElse(null);
            }
        }
        return null;
    }

    /** True when the KB's store can run hybrid (keyword + vector) retrieval: Postgres only. */
    public boolean supportsHybrid(KnowledgeBaseEntity kb) {
        if (kb.getVectorDatabaseId() == null) {
            return true;
        }
        try {
            VectorDatabaseService.ResolvedStore resolved = vectorDatabases.resolveForEnvironment(kb.getVectorDatabaseId(), kb.getEnvironmentId());
            return embeddingStoreFactory.supportsKeywordSearch(resolved.spec().provider());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The KB's keyword search for hybrid mode, or null (vector mode, or a store that can't). */
    public KeywordSearch keywordSearch(KnowledgeBaseEntity kb, RetrievalSettings settings) {
        if (!settings.hybrid()) {
            return null;
        }
        try {
            if (kb.getVectorDatabaseId() == null) {
                if (kb.getVectorStoreRef() == null || kb.getVectorStoreRef().isBlank()) {
                    return null;
                }
                return embeddingStoreFactory.keywordSearch(VectorDatabaseSpec.builtIn(), kb.getVectorStoreRef(),
                        settings.keywordLanguage(), null, null).orElse(null);
            }
            VectorDatabaseService.ResolvedStore resolved = vectorDatabases.resolveForEnvironment(kb.getVectorDatabaseId(), kb.getEnvironmentId());
            return embeddingStoreFactory.keywordSearch(resolved.spec(), resolved.collection(), settings.keywordLanguage(),
                    KB_METADATA_KEY, kb.getId().toString()).orElse(null);
        } catch (RuntimeException e) {
            return null; // hybrid is best effort: vector-only retrieval still runs
        }
    }

    /** True when the KB has never been indexed into its current store. */
    public static boolean isNotIndexed(KnowledgeBaseEntity kb) {
        if (kb.getVectorDatabaseId() == null) {
            return kb.getVectorStoreRef() == null || kb.getVectorStoreRef().isBlank();
        }
        return kb.getLastRefreshedAt() == null || kb.isNeedsReindex();
    }

    /** Whether {@code rerankerId} belongs to the same project as the KB (body-scoped id check). */
    public boolean rerankerBelongsToKbProject(KnowledgeBaseEntity kb, UUID rerankerId) {
        Optional<UUID> kbProject = environmentRepository.findById(kb.getEnvironmentId())
                .map(EnvironmentEntity::getProjectId);
        return kbProject.isPresent() && rerankers.projectOf(rerankerId).equals(kbProject);
    }

    public ContentRetriever retriever(KnowledgeBaseEntity kb, EmbeddingModel embeddingModel, RetrievalSettings settings) {
        EmbeddingStore<TextSegment> store = storeFor(kb, 0, StoreMode.READ);
        return liveSourcesOnly(kb, knowledgeRetrieverFactory.retrieverFor(kb.getSlug(), store, embeddingModel, settings,
                scoringModel(settings, kb.getEnvironmentId()), searchFilter(kb), keywordSearch(kb, settings)));
    }

    /** Candidate retriever without re-ranking (hybrid when the KB is), fetching {@code settings.topK()} — test-query "before" lists. */
    public ContentRetriever vectorRetriever(KnowledgeBaseEntity kb, EmbeddingModel embeddingModel, RetrievalSettings settings) {
        EmbeddingStore<TextSegment> store = storeFor(kb, 0, StoreMode.READ);
        return liveSourcesOnly(kb, knowledgeRetrieverFactory.retrieverFor(kb.getSlug(), store, embeddingModel, settings, null, searchFilter(kb),
                keywordSearch(kb, settings)));
    }

    /**
     * Wraps {@code delegate} so each retrieval drops matches whose {@code sourceId} metadata isn't
     * one of the KB's current sources (read per call: one indexed query). Deleting a source removes
     * its vectors ({@link KnowledgeVectorCleanupService}); this guards against vectors a store
     * couldn't delete (Vespa) or that predate that fix. A match without a {@code sourceId} is kept.
     * Runs after the vector search / reranking, so a KB with stale vectors may return fewer than topK.
     */
    public ContentRetriever liveSourcesOnly(KnowledgeBaseEntity kb, ContentRetriever delegate) {
        UUID kbId = kb.getId();
        return query -> {
            List<Content> contents = delegate.retrieve(query);
            if (contents == null || contents.isEmpty()) {
                return contents;
            }
            Set<String> live = kbSourceRepository.findByKnowledgeBaseId(kbId).stream()
                    .map(KbSourceEntity::getId).map(UUID::toString).collect(Collectors.toSet());
            return dropDeletedSources(contents, live);
        };
    }

    static List<Content> dropDeletedSources(List<Content> contents, Set<String> liveSourceIds) {
        return contents.stream().filter(content -> {
            String sourceId = content.textSegment() == null || content.textSegment().metadata() == null
                    ? null : content.textSegment().metadata().getString(KbVectorRemoval.SOURCE_METADATA_KEY);
            return sourceId == null || liveSourceIds.contains(sourceId);
        }).toList();
    }

    private void ensureVectorStoreRef(KnowledgeBaseEntity kb, StoreMode mode) {
        if (kb.getVectorStoreRef() != null && !kb.getVectorStoreRef().isBlank()) {
            return;
        }
        if (mode == StoreMode.READ) {
            throw new IllegalArgumentException("Knowledge base has not been indexed yet — run a reindex first");
        }
        // Valid, safe Postgres identifier derived from the KB's uuid — stable across reindexes.
        kb.setVectorStoreRef("kb_vectors_" + kb.getId().toString().replace("-", ""));
        knowledgeBaseRepository.save(kb);
    }
}
