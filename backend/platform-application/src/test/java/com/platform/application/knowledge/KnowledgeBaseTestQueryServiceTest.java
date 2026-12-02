package com.platform.application.knowledge;

import com.platform.application.apikey.ApiKeyService;
import com.platform.application.knowledge.KnowledgeBaseTestQueryService.EnvironmentQueryMatch;
import com.platform.application.knowledge.KnowledgeBaseTestQueryService.EnvironmentTestQueryResult;
import com.platform.application.knowledge.KnowledgeBaseTestQueryService.KnowledgeBaseQueryGroup;
import com.platform.domain.KnowledgeBase;
import com.platform.domain.Provider;
import com.platform.domain.SyncStatus;
import com.platform.langchain4j.assembly.EmbeddingModelFactory;
import com.platform.langchain4j.retrieval.KnowledgeRetrieverFactory;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Covers the environment-wide {@link KnowledgeBaseTestQueryService#queryEnvironment} — the
 * grouping/cross-KB-ranking logic added on top of the pre-existing single-KB {@code query}:
 * DIRTY/CONFLICT and retrieval-disabled (no embeddingModelConfigId) KBs are skipped entirely,
 * results are always grouped per KB, a flat combined ranking is produced only when every KB that
 * actually returned results shares the exact same embedding model, and one KB's retrieval failure
 * never fails the whole call.
 */
class KnowledgeBaseTestQueryServiceTest {

    private static final UUID ENV_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();

    private KnowledgeBaseRepository knowledgeBaseRepository;
    private ModelConfigRepository modelConfigRepository;
    private KnowledgeRetrieverFactory knowledgeRetrieverFactory;
    private KnowledgeBaseTestQueryService service;
    private KnowledgeRetrievalService knowledgeRetrievalService;

    /** kbId -> canned matches this test wants {@code retrieveFor} to return for that KB. */
    private final Map<UUID, List<Content>> mattersByKbId = new HashMap<>();
    /** kbId -> the failure {@code retrieverFor} should throw instead of returning a retriever. */
    private final Map<UUID, RuntimeException> failuresByKbId = new HashMap<>();

    @BeforeEach
    void setUp() {
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        modelConfigRepository = mock(ModelConfigRepository.class);
        ApiKeyService apiKeyService = mock(ApiKeyService.class);
        EmbeddingModelFactory embeddingModelFactory = mock(EmbeddingModelFactory.class);
        knowledgeRetrieverFactory = mock(KnowledgeRetrieverFactory.class);
        DataSource dataSource = mock(DataSource.class);

        when(embeddingModelFactory.createEmbeddingModel(any(), any())).thenReturn(mock(EmbeddingModel.class));

        // queryEnvironment goes through the chat turn's own pipeline: settings from
        // KnowledgeRetrievalService.settings (here the real resolver, no reranker defaults), and
        // KnowledgeRetrievalService.retriever routed to the canned matches for that KB.
        knowledgeRetrievalService = mock(KnowledgeRetrievalService.class);
        when(knowledgeRetrievalService.settings(any(), any())).thenAnswer(invocation -> {
            KnowledgeBaseEntity kb = invocation.getArgument(0);
            return RetrievalSettingsResolver.resolve(kb.getRetrievalConfig(), kb.getChunkingConfig(), invocation.getArgument(1));
        });
        when(knowledgeRetrievalService.retriever(any(), any(), any())).thenAnswer(invocation -> {
            KnowledgeBaseEntity kb = invocation.getArgument(0);
            RuntimeException failure = failuresByKbId.get(kb.getId());
            if (failure != null) {
                throw failure;
            }
            ContentRetriever retriever = mock(ContentRetriever.class);
            when(retriever.retrieve(any())).thenReturn(mattersByKbId.getOrDefault(kb.getId(), List.of()));
            return retriever;
        });

        service = new KnowledgeBaseTestQueryService(
                knowledgeBaseRepository, modelConfigRepository, apiKeyService,
                embeddingModelFactory, knowledgeRetrieverFactory, dataSource,
                knowledgeRetrievalService, com.platform.application.TestProviders.empty());
    }

    private KnowledgeBaseEntity kb(String slug, SyncStatus syncStatus, UUID embeddingModelConfigId, boolean indexed) {
        return KnowledgeBaseEntity.builder()
                .id(UUID.randomUUID()).environmentId(ENV_ID).slug(slug).filePath("knowledge/" + slug + "/kb.yaml")
                .syncStatus(syncStatus).embeddingModelConfigId(embeddingModelConfigId)
                .vectorStoreRef(indexed ? "kb_vectors_" + slug : null)
                .updatedAt(Instant.now())
                .build();
    }

    private void modelConfig(UUID id) {
        when(modelConfigRepository.findById(id)).thenReturn(Optional.of(
                ModelConfigEntity.builder().id(id).projectId(PROJECT_ID).provider(Provider.OLLAMA)
                        .modelName("embed-model").maxRetries(3).retryInitialDelayMs(500).retryBackoffMultiplier(2.0).build()));
    }

    private static Content contentWithScore(String text, double score) {
        TextSegment segment = TextSegment.from(text, new Metadata().put("sourceId", UUID.randomUUID().toString()).put("sourceUri", "https://example.com"));
        return Content.from(segment, Map.of(ContentMetadata.SCORE, score));
    }

    @Test
    void queryEnvironment_skipsDraftAndRetrievalDisabledKbs_onlyQueriesPublishedRetrievalEnabledOnes() {
        UUID modelId = UUID.randomUUID();
        modelConfig(modelId);
        KnowledgeBaseEntity published = kb("published-kb", SyncStatus.CLEAN, modelId, true);
        KnowledgeBaseEntity draft = kb("draft-kb", SyncStatus.DIRTY, modelId, true);
        KnowledgeBaseEntity conflicted = kb("conflicted-kb", SyncStatus.CONFLICT, modelId, true);
        KnowledgeBaseEntity noEmbeddingModel = kb("no-embedding-kb", SyncStatus.CLEAN, null, true);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID))
                .thenReturn(List.of(published, draft, conflicted, noEmbeddingModel));
        mattersByKbId.put(published.getId(), List.of(contentWithScore("hello world", 0.9)));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "hello", null);

        assertEquals(1, result.knowledgeBasesQueried());
        assertEquals(1, result.byKnowledgeBase().size());
        assertEquals("published-kb", result.byKnowledgeBase().get(0).knowledgeBaseSlug());
        assertEquals(1, result.byKnowledgeBase().get(0).matches().size());
    }

    @Test
    void queryEnvironment_producesFlatCombinedRanking_whenAllQualifyingKbsShareTheSameEmbeddingModel() {
        UUID sharedModelId = UUID.randomUUID();
        modelConfig(sharedModelId);
        KnowledgeBaseEntity kbA = kb("kb-a", SyncStatus.CLEAN, sharedModelId, true);
        KnowledgeBaseEntity kbB = kb("kb-b", SyncStatus.CLEAN, sharedModelId, true);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(kbA, kbB));
        mattersByKbId.put(kbA.getId(), List.of(contentWithScore("a-low", 0.5), contentWithScore("a-high", 0.95)));
        mattersByKbId.put(kbB.getId(), List.of(contentWithScore("b-mid", 0.7)));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "query", 10);

        assertTrue(result.scoresComparableAcrossKnowledgeBases());
        assertEquals(3, result.combinedRanking().size());
        // Sorted descending by score across BOTH knowledge bases, not grouped/interleaved.
        List<String> textsInOrder = result.combinedRanking().stream().map(EnvironmentQueryMatch::text).toList();
        assertEquals(List.of("a-high", "b-mid", "a-low"), textsInOrder);
        // Each combined-ranking entry is still labeled with which KB it came from.
        assertEquals("kb-a", result.combinedRanking().get(0).knowledgeBaseSlug());
        assertEquals("kb-b", result.combinedRanking().get(1).knowledgeBaseSlug());
    }

    @Test
    void queryEnvironment_withoutAnOverrideRetrievesEachKbWithItsOwnTopK() {
        UUID modelId = UUID.randomUUID();
        modelConfig(modelId);
        KnowledgeBaseEntity kb = kb("kb", SyncStatus.CLEAN, modelId, true);
        kb.setRetrievalConfig(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("topK", 3));
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(kb));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "query", null);

        // The test used a flat default instead of the KB's retrieval.topK the chat turn uses.
        assertEquals(3, result.maxResultsPerKnowledgeBase());
        org.mockito.ArgumentCaptor<com.platform.domain.integration.RetrievalSettings> captor =
                org.mockito.ArgumentCaptor.forClass(com.platform.domain.integration.RetrievalSettings.class);
        org.mockito.Mockito.verify(knowledgeRetrievalService).retriever(any(), any(), captor.capture());
        assertEquals(3, captor.getValue().topK());
    }

    @Test
    void queryEnvironment_appliesTheKbsConfiguredRerankerLikeTheChatTurn() {
        // The KB has a reranker (keep top 3 of 10 candidates). The environment test used to
        // force rerankerId=null and return 5 un-reranked matches; it must hand the runtime retriever
        // the KB's own settings, reranker included, and report rerankKeepTop as the count.
        UUID modelId = UUID.randomUUID();
        UUID rerankerId = UUID.randomUUID();
        modelConfig(modelId);
        KnowledgeBaseEntity kb = kb("kb", SyncStatus.CLEAN, modelId, true);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(kb));
        org.mockito.Mockito.doReturn(new com.platform.domain.integration.RetrievalSettings(5, 0.6, rerankerId, 10, 3, 0.1, com.platform.domain.integration.RetrievalSettings.MODE_VECTOR, null, null, null, com.platform.domain.integration.RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD))
                .when(knowledgeRetrievalService).settings(any(), any());
        Content reranked = Content.from(TextSegment.from("best", new Metadata()),
                Map.of(ContentMetadata.SCORE, 0.8, ContentMetadata.RERANKED_SCORE, 0.66));
        mattersByKbId.put(kb.getId(), List.of(reranked));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "query", null);

        org.mockito.ArgumentCaptor<com.platform.domain.integration.RetrievalSettings> captor =
                org.mockito.ArgumentCaptor.forClass(com.platform.domain.integration.RetrievalSettings.class);
        org.mockito.Mockito.verify(knowledgeRetrievalService).retriever(any(), any(), captor.capture());
        assertEquals(rerankerId, captor.getValue().rerankerId());
        assertEquals(3, result.maxResultsPerKnowledgeBase());
        KnowledgeBaseQueryGroup group = result.byKnowledgeBase().get(0);
        assertEquals(rerankerId, group.rerankerId());
        assertEquals(0.66, group.matches().get(0).rerankScore());
        org.mockito.Mockito.verify(knowledgeRetrieverFactory, org.mockito.Mockito.never()).retrieverFor(any(KnowledgeBase.class), any(), any());
    }

    @Test
    void queryEnvironment_explicitMaxResultsCapsTheRerankedKeepTop() {
        UUID modelId = UUID.randomUUID();
        modelConfig(modelId);
        KnowledgeBaseEntity kb = kb("kb", SyncStatus.CLEAN, modelId, true);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(kb));
        org.mockito.Mockito.doReturn(new com.platform.domain.integration.RetrievalSettings(5, 0.6, UUID.randomUUID(), 10, 3, 0.1, com.platform.domain.integration.RetrievalSettings.MODE_VECTOR, null, null, null, com.platform.domain.integration.RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD))
                .when(knowledgeRetrievalService).settings(any(), any());

        service.queryEnvironment(ENV_ID, "query", 2);

        org.mockito.ArgumentCaptor<com.platform.domain.integration.RetrievalSettings> captor =
                org.mockito.ArgumentCaptor.forClass(com.platform.domain.integration.RetrievalSettings.class);
        org.mockito.Mockito.verify(knowledgeRetrievalService).retriever(any(), any(), captor.capture());
        assertEquals(2, captor.getValue().topK());
        assertEquals(2, captor.getValue().rerankKeepTop());
    }

    @Test
    void queryEnvironment_combinedRankingIsTruncatedToMaxResults() {
        UUID sharedModelId = UUID.randomUUID();
        modelConfig(sharedModelId);
        KnowledgeBaseEntity kbA = kb("kb-a", SyncStatus.CLEAN, sharedModelId, true);
        KnowledgeBaseEntity kbB = kb("kb-b", SyncStatus.CLEAN, sharedModelId, true);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(kbA, kbB));
        mattersByKbId.put(kbA.getId(), List.of(contentWithScore("a1", 0.9), contentWithScore("a2", 0.8)));
        mattersByKbId.put(kbB.getId(), List.of(contentWithScore("b1", 0.7), contentWithScore("b2", 0.6)));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "query", 2);

        assertEquals(2, result.combinedRanking().size());
        assertEquals(List.of("a1", "a2"), result.combinedRanking().stream().map(EnvironmentQueryMatch::text).toList());
    }

    @Test
    void queryEnvironment_doesNotFlattenRanking_whenQualifyingKbsUseDifferentEmbeddingModels() {
        UUID modelOne = UUID.randomUUID();
        UUID modelTwo = UUID.randomUUID();
        modelConfig(modelOne);
        modelConfig(modelTwo);
        KnowledgeBaseEntity kbA = kb("kb-a", SyncStatus.CLEAN, modelOne, true);
        KnowledgeBaseEntity kbB = kb("kb-b", SyncStatus.CLEAN, modelTwo, true);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(kbA, kbB));
        // kb-b's raw score is numerically higher, but it's from a DIFFERENT embedding model/space —
        // must never be flat-merged with kb-a's as if directly comparable.
        mattersByKbId.put(kbA.getId(), List.of(contentWithScore("a-match", 0.5)));
        mattersByKbId.put(kbB.getId(), List.of(contentWithScore("b-match", 0.99)));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "query", null);

        assertFalse(result.scoresComparableAcrossKnowledgeBases());
        assertTrue(result.combinedRanking().isEmpty(), "must not silently produce a meaningless merged ranking");
        // The real results are still available, just kept grouped per KB instead.
        assertEquals(2, result.byKnowledgeBase().size());
        Map<String, KnowledgeBaseQueryGroup> bySlug = new HashMap<>();
        result.byKnowledgeBase().forEach(g -> bySlug.put(g.knowledgeBaseSlug(), g));
        assertEquals(1, bySlug.get("kb-a").matches().size());
        assertEquals("a-match", bySlug.get("kb-a").matches().get(0).text());
        assertEquals(1, bySlug.get("kb-b").matches().size());
        assertEquals("b-match", bySlug.get("kb-b").matches().get(0).text());
    }

    @Test
    void queryEnvironment_isolatesOneKbsFailure_fromTheOthers() {
        UUID okModelId = UUID.randomUUID();
        UUID brokenModelId = UUID.randomUUID();
        modelConfig(okModelId);
        // Deliberately no modelConfig(brokenModelId) stub — findById returns empty, so
        // retrieveMatches throws "Configured embedding model config no longer exists".
        KnowledgeBaseEntity healthyKb = kb("healthy-kb", SyncStatus.CLEAN, okModelId, true);
        KnowledgeBaseEntity brokenKb = kb("broken-kb", SyncStatus.CLEAN, brokenModelId, true);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(healthyKb, brokenKb));
        mattersByKbId.put(healthyKb.getId(), List.of(contentWithScore("fine", 0.8)));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "query", null);

        assertEquals(2, result.knowledgeBasesQueried());
        Map<String, KnowledgeBaseQueryGroup> bySlug = new HashMap<>();
        result.byKnowledgeBase().forEach(g -> bySlug.put(g.knowledgeBaseSlug(), g));

        KnowledgeBaseQueryGroup healthy = bySlug.get("healthy-kb");
        assertEquals(1, healthy.matches().size());
        assertEquals(null, healthy.error());

        KnowledgeBaseQueryGroup broken = bySlug.get("broken-kb");
        assertTrue(broken.matches().isEmpty());
        assertTrue(broken.error() != null && broken.error().contains("no longer exists"));

        // Only the one successful KB counts toward comparability/combined ranking.
        assertTrue(result.scoresComparableAcrossKnowledgeBases());
        assertEquals(1, result.combinedRanking().size());
    }

    @Test
    void queryEnvironment_notIndexedYetKbSurfacesAsPerKbError() {
        UUID modelId = UUID.randomUUID();
        modelConfig(modelId);
        KnowledgeBaseEntity notIndexed = kb("not-indexed-kb", SyncStatus.CLEAN, modelId, false);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(notIndexed));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "query", null);

        assertEquals(1, result.byKnowledgeBase().size());
        assertTrue(result.byKnowledgeBase().get(0).matches().isEmpty());
        assertTrue(result.byKnowledgeBase().get(0).error().contains("not been indexed yet"));
        assertFalse(result.scoresComparableAcrossKnowledgeBases());
    }

    @Test
    void queryEnvironment_noQualifyingKbs_returnsEmptyNotComparable() {
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of());

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "query", null);

        assertEquals(0, result.knowledgeBasesQueried());
        assertTrue(result.byKnowledgeBase().isEmpty());
        assertFalse(result.scoresComparableAcrossKnowledgeBases());
        assertTrue(result.combinedRanking().isEmpty());
    }

    @Test
    void queryEnvironment_rejectsBlankQuery() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.queryEnvironment(ENV_ID, "  ", null));
    }

    // ------------------------------------------------------------------ docs/retrieval.md follow-ups

    private static Content scored(String text, double relevance) {
        TextSegment segment = TextSegment.from(text, new Metadata().put("sourceId", UUID.randomUUID().toString())
                .put(com.platform.langchain4j.retrieval.RetrievalRelevance.RELEVANCE, relevance)
                .put(com.platform.langchain4j.retrieval.RetrievalRelevance.SOURCE, "vector+keyword")
                .put(com.platform.langchain4j.retrieval.RetrievalRelevance.RRF_SCORE, 0.03));
        return Content.from(segment, Map.of(ContentMetadata.SCORE, 0.8));
    }

    @Test
    void queryEnvironment_carriesRelevanceAndWeakHitWithTheKbThreshold() throws Exception {
        UUID modelId = UUID.randomUUID();
        modelConfig(modelId);
        KnowledgeBaseEntity strict = kb("strict-kb", SyncStatus.CLEAN, modelId, true);
        strict.setRetrievalConfig(new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"weakHitThreshold\":0.7}"));
        KnowledgeBaseEntity lenient = kb("lenient-kb", SyncStatus.CLEAN, modelId, true);
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(strict, lenient));
        mattersByKbId.put(strict.getId(), List.of(scored("a", 0.6)));
        mattersByKbId.put(lenient.getId(), List.of(scored("b", 0.6)));

        EnvironmentTestQueryResult result = service.queryEnvironment(ENV_ID, "q", null);

        KnowledgeBaseQueryGroup strictGroup = result.byKnowledgeBase().get(0);
        assertEquals(Boolean.TRUE, strictGroup.weakHit());
        assertEquals(Boolean.FALSE, result.byKnowledgeBase().get(1).weakHit());
        EnvironmentQueryMatch match = strictGroup.matches().get(0);
        assertEquals(0.6, match.relevance(), 1e-9);
        assertEquals("vector+keyword", match.retrievalSource());
        assertEquals(0.03, match.rrfScore(), 1e-9);
    }

    @Test
    void singleKbQuery_appliesTheKbsLlmReranker() throws Exception {
        UUID modelId = UUID.randomUUID();
        UUID chatModel = UUID.randomUUID();
        modelConfig(modelId);
        KnowledgeBaseEntity kb = kb("llm-kb", SyncStatus.CLEAN, modelId, true);
        kb.setRetrievalConfig(new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree("{\"llmRerankModelConfigId\":\"" + chatModel + "\",\"rerankKeepTop\":1}"));
        when(knowledgeBaseRepository.findById(kb.getId())).thenReturn(Optional.of(kb));
        List<Content> candidates = List.of(scored("first by vector", 0.9), scored("best by the llm", 0.4));
        ContentRetriever candidateRetriever = mock(ContentRetriever.class);
        when(candidateRetriever.retrieve(any())).thenReturn(candidates);
        when(knowledgeRetrievalService.vectorRetriever(any(), any(), any())).thenReturn(candidateRetriever);
        when(knowledgeRetrievalService.liveSourcesOnly(any(), any())).thenReturn(candidateRetriever);
        // The LLM ranks passage 2 first.
        when(knowledgeRetrievalService.scoringModel(any(com.platform.domain.integration.RetrievalSettings.class), any()))
                .thenReturn(new com.platform.langchain4j.retrieval.LlmListwiseScoringModel(new dev.langchain4j.model.chat.ChatModel() {
                    @Override
                    public dev.langchain4j.model.chat.response.ChatResponse doChat(dev.langchain4j.model.chat.request.ChatRequest request) {
                        return dev.langchain4j.model.chat.response.ChatResponse.builder()
                                .aiMessage(dev.langchain4j.data.message.AiMessage.from("{\"ranking\": [2, 1]}")).build();
                    }
                }, "test"));

        KnowledgeBaseTestQueryService.TestQueryResult result = service.query(kb.getId(), "q", null, null, true);

        assertTrue(result.reranked());
        assertEquals(chatModel, result.llmRerankModelConfigId());
        assertEquals(1, result.matches().size());
        assertEquals("best by the llm", result.matches().get(0).text());
        assertEquals(1.0, result.matches().get(0).relevance(), 1e-9); // re-rank relevance wins
        assertEquals(2, result.before().size());
        assertEquals(Boolean.FALSE, result.weakHit());

        // "none" forces plain retrieval: no re-ranking at all.
        KnowledgeBaseTestQueryService.TestQueryResult none = service.query(kb.getId(), "q", null, "none", false);
        assertFalse(Boolean.TRUE.equals(none.reranked()));
        assertEquals(null, none.llmRerankModelConfigId());
    }
}
