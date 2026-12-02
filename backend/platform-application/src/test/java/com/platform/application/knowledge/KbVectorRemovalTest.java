package com.platform.application.knowledge;

import com.platform.langchain4j.integration.ClientSideFilteringEmbeddingStore;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link KbVectorRemoval} per store behaviour, against a mocked {@link EmbeddingStore}: native
 * filtered delete (pgvector built-in / external, Qdrant, Weaviate, Chroma, ...), remove-by-ids
 * (Pinecone, Cassandra, Couchbase, Cosmos: no {@code removeAll(Filter)} in LangChain4j), nothing
 * (Vespa), and the filters themselves (what ingestion tags: {@code sourceId} + {@code knowledgeBaseId}).
 */
@SuppressWarnings("unchecked")
class KbVectorRemovalTest {

    private static final UUID SOURCE = UUID.randomUUID();
    private static final UUID OTHER_SOURCE = UUID.randomUUID();

    private static KnowledgeBaseEntity builtInKb() {
        return KnowledgeBaseEntity.builder().id(UUID.randomUUID()).environmentId(UUID.randomUUID())
                .vectorStoreRef("kb_vectors_" + UUID.randomUUID().toString().replace("-", "")).embeddingDimension(4).build();
    }

    private static KnowledgeBaseEntity sharedKb() {
        return KnowledgeBaseEntity.builder().id(UUID.randomUUID()).environmentId(UUID.randomUUID())
                .vectorDatabaseId(UUID.randomUUID()).embeddingDimension(4).build();
    }

    /** Metadata exactly as KnowledgeIngestionService.ingestSource writes it. */
    private static Metadata tagged(KnowledgeBaseEntity kb, UUID sourceId) {
        return new Metadata().put("sourceId", sourceId.toString()).put("sourceUri", "x")
                .put(KnowledgeRetrievalService.KB_METADATA_KEY, kb.getId().toString());
    }

    private static EmbeddingSearchResult<TextSegment> result(String... ids) {
        List<EmbeddingMatch<TextSegment>> matches = new ArrayList<>();
        for (String id : ids) {
            matches.add(new EmbeddingMatch<>(0.5, id, Embedding.from(new float[]{1, 0, 0, 0}), TextSegment.from("t")));
        }
        return new EmbeddingSearchResult<>(matches);
    }

    // ------------------------------------------------------------------ filters

    @Test
    void sourceFilter_builtIn_matchesOnlyThatSource() {
        KnowledgeBaseEntity kb = builtInKb();
        Filter filter = KbVectorRemoval.sourceFilter(kb, SOURCE);
        assertTrue(filter.test(tagged(kb, SOURCE)));
        assertFalse(filter.test(tagged(kb, OTHER_SOURCE)));
    }

    @Test
    void sourceFilter_sharedCollection_isScopedToTheKb() {
        KnowledgeBaseEntity kb = sharedKb();
        KnowledgeBaseEntity otherKb = sharedKb();
        Filter filter = KbVectorRemoval.sourceFilter(kb, SOURCE);
        assertTrue(filter.test(tagged(kb, SOURCE)));
        assertFalse(filter.test(tagged(kb, OTHER_SOURCE)));
        assertFalse(filter.test(tagged(otherKb, SOURCE)), "another KB's vectors in the shared collection are never touched");
    }

    @Test
    void orphanFilter_matchesOnlyDeletedSourcesOfThisKb() {
        KnowledgeBaseEntity kb = sharedKb();
        Filter filter = KbVectorRemoval.orphanFilter(kb, List.of(SOURCE));
        assertFalse(filter.test(tagged(kb, SOURCE)));
        assertTrue(filter.test(tagged(kb, OTHER_SOURCE)));
        assertFalse(filter.test(tagged(sharedKb(), OTHER_SOURCE)));
    }

    @Test
    void orphanFilter_withNoLiveSource_isTheWholeKb() {
        assertNull(KbVectorRemoval.orphanFilter(builtInKb(), List.of()), "built-in per-KB table: removeAll()");
        KnowledgeBaseEntity kb = sharedKb();
        Filter filter = KbVectorRemoval.orphanFilter(kb, List.of());
        assertTrue(filter.test(tagged(kb, SOURCE)));
        assertFalse(filter.test(tagged(sharedKb(), SOURCE)));
    }

    // ------------------------------------------------------------------ stores

    @Test
    void nativeFilteredDelete_pgvectorQdrantChromaWeaviate() {
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        KnowledgeBaseEntity kb = sharedKb();
        Filter filter = KbVectorRemoval.sourceFilter(kb, SOURCE);

        assertEquals(KbVectorRemoval.Outcome.REMOVED, KbVectorRemoval.remove(store, filter, 4));

        verify(store).removeAll(filter);
        verify(store, never()).search(any());
        verify(store, never()).removeAll(anyCollection());
    }

    @Test
    void nullFilter_clearsTheWholeBuiltInTable() {
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        assertEquals(KbVectorRemoval.Outcome.REMOVED, KbVectorRemoval.remove(store, null, 4));
        verify(store).removeAll();
    }

    @Test
    void noFilteredDelete_pineconeCassandraCouchbase_removesByIdsFoundThroughAFilteredSearch() {
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        Filter filter = KbVectorRemoval.sourceFilter(sharedKb(), SOURCE);
        doThrow(new UnsupportedFeatureException("Not supported yet.")).when(store).removeAll(any(Filter.class));
        when(store.search(any())).thenReturn(result("a", "b"), result("c"), result());

        assertEquals(KbVectorRemoval.Outcome.REMOVED_BY_IDS, KbVectorRemoval.remove(store, filter, 4));

        ArgumentCaptor<EmbeddingSearchRequest> request = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        verify(store, times(3)).search(request.capture());
        assertEquals(filter, request.getValue().filter());
        assertEquals(4, request.getValue().queryEmbedding().dimension());
        assertEquals(0.0, request.getValue().minScore());
        ArgumentCaptor<Collection<String>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(store, times(2)).removeAll(ids.capture());
        assertEquals(List.of(List.of("a", "b"), List.of("c")), ids.getAllValues());
    }

    @Test
    void filterTheMapperRejects_weaviateIsNotIn_fallsBackToIds() {
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        doThrow(new IllegalArgumentException("Unsupported filter type: IsNotIn")).when(store).removeAll(any(Filter.class));
        when(store.search(any())).thenReturn(result("a"), result());

        Filter filter = KbVectorRemoval.orphanFilter(sharedKb(), List.of(SOURCE));
        assertEquals(KbVectorRemoval.Outcome.REMOVED_BY_IDS, KbVectorRemoval.remove(store, filter, 4));
        verify(store).removeAll(List.of("a"));
    }

    @Test
    void eventuallyConsistentStore_stopsWhenDeletedIdsKeepShowingUp() {
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        doThrow(new UnsupportedFeatureException("no")).when(store).removeAll(any(Filter.class));
        when(store.search(any())).thenReturn(result("a"));

        assertEquals(KbVectorRemoval.Outcome.REMOVED_BY_IDS,
                KbVectorRemoval.remove(store, KbVectorRemoval.sourceFilter(sharedKb(), SOURCE), 4));
        verify(store, times(1)).removeAll(anyCollection());
        verify(store, times(2)).search(any());
    }

    @Test
    void vespa_neitherFilterNorIdDelete_isUnsupported() {
        EmbeddingStore<TextSegment> vespa = mock(EmbeddingStore.class);
        doThrow(new UnsupportedFeatureException("no")).when(vespa).removeAll(any(Filter.class));
        doThrow(new UnsupportedFeatureException("no")).when(vespa).removeAll(anyCollection());
        KnowledgeBaseEntity kb = sharedKb();
        when(vespa.search(any())).thenReturn(new EmbeddingSearchResult<>(List.of(new EmbeddingMatch<>(0.5, "a",
                Embedding.from(new float[]{1, 0, 0, 0}), TextSegment.from("t", tagged(kb, SOURCE))))));
        EmbeddingStore<TextSegment> wrapped = new ClientSideFilteringEmbeddingStore(vespa);

        assertEquals(KbVectorRemoval.Outcome.UNSUPPORTED,
                KbVectorRemoval.remove(wrapped, KbVectorRemoval.sourceFilter(kb, SOURCE), 4));
        verify(vespa, never()).removeAll();
    }

    @Test
    void noDimension_disablesTheIdFallback() {
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        doThrow(new UnsupportedFeatureException("no")).when(store).removeAll(any(Filter.class));
        assertEquals(KbVectorRemoval.Outcome.UNSUPPORTED,
                KbVectorRemoval.remove(store, KbVectorRemoval.sourceFilter(sharedKb(), SOURCE), null));
        verify(store, never()).search(any());
    }

    @Test
    void unreachableStore_failsWithoutThrowingOrFallingBack() {
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        doThrow(new RuntimeException("UNAVAILABLE: io exception")).when(store).removeAll(any(Filter.class));
        assertEquals(KbVectorRemoval.Outcome.FAILED,
                KbVectorRemoval.remove(store, KbVectorRemoval.sourceFilter(sharedKb(), SOURCE), 4));
        verify(store, never()).search(any());
    }

    // ------------------------------------------------------------------ reindex orphan purge

    private static KbSourceEntity source(UUID id) {
        return KbSourceEntity.builder().id(id).build();
    }

    @Test
    void reindexPurgesOrphansByNotIn_whenTheStoreSupportsIt() {
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        KnowledgeBaseEntity kb = sharedKb();

        KnowledgeIngestionService.purgeOrphans(kb, store, List.of(source(SOURCE)), 4);

        ArgumentCaptor<Filter> filter = ArgumentCaptor.forClass(Filter.class);
        verify(store, times(1)).removeAll(filter.capture());
        assertTrue(filter.getValue().test(tagged(kb, OTHER_SOURCE)));
        assertFalse(filter.getValue().test(tagged(kb, SOURCE)));
    }

    @Test
    void reindexPurgesTheWholeKb_whenNotInIsUnsupportedOnAClientSideFilteredStore() {
        EmbeddingStore<TextSegment> weaviate = mock(EmbeddingStore.class);
        KnowledgeBaseEntity kb = sharedKb();
        Filter kbOnly = KnowledgeRetrievalService.kbFilter(kb);
        doThrow(new IllegalArgumentException("IsNotIn")).when(weaviate).removeAll(org.mockito.ArgumentMatchers.<Filter>argThat(f -> !kbOnly.equals(f)));
        when(weaviate.search(any())).thenReturn(result());

        KnowledgeIngestionService.purgeOrphans(kb, new ClientSideFilteringEmbeddingStore(weaviate), List.of(source(SOURCE)), 4);

        verify(weaviate).removeAll(kbOnly);
    }

    @Test
    void reindexKeepsTheIdPurge_whenTheStoreFiltersSearchesNatively() {
        EmbeddingStore<TextSegment> pinecone = mock(EmbeddingStore.class);
        doThrow(new UnsupportedFeatureException("no")).when(pinecone).removeAll(any(Filter.class));
        when(pinecone.search(any())).thenReturn(result("orphan"), result());

        KnowledgeIngestionService.purgeOrphans(sharedKb(), pinecone, List.of(source(SOURCE)), 4);

        verify(pinecone).removeAll(List.of("orphan"));
        verify(pinecone, times(1)).removeAll(any(Filter.class)); // no whole-KB purge
    }
}
