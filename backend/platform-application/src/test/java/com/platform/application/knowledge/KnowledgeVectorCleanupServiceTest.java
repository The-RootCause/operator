package com.platform.application.knowledge;

import com.platform.langchain4j.integration.StoreMode;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class KnowledgeVectorCleanupServiceTest {

    private KnowledgeRetrievalService retrieval;
    private KnowledgeBaseRepository knowledgeBaseRepository;
    private JdbcTemplate jdbc;
    private KnowledgeVectorCleanupService service;
    private EmbeddingStore<TextSegment> store;

    @BeforeEach
    void setUp() {
        retrieval = mock(KnowledgeRetrievalService.class);
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        jdbc = mock(JdbcTemplate.class);
        store = mock(EmbeddingStore.class);
        when(retrieval.storeFor(any(), eq(0), eq(StoreMode.READ))).thenReturn(store);
        service = new KnowledgeVectorCleanupService(retrieval, knowledgeBaseRepository, jdbc, mock(PlatformTransactionManager.class));
    }

    private static KnowledgeBaseEntity shared() {
        return KnowledgeBaseEntity.builder().id(UUID.randomUUID()).environmentId(UUID.randomUUID())
                .vectorDatabaseId(UUID.randomUUID()).lastRefreshedAt(Instant.now()).embeddingDimension(4).build();
    }

    @Test
    void sourceDeleted_removesThatSourcesVectorsFromTheKbsStore() {
        KnowledgeBaseEntity kb = shared();
        UUID sourceId = UUID.randomUUID();

        service.sourceDeleted(kb, sourceId); // no transaction active: runs immediately

        verify(store).removeAll(KbVectorRemoval.sourceFilter(kb, sourceId));
        verify(knowledgeBaseRepository, never()).save(any());
    }

    @Test
    void sourceDeleted_onAStoreThatCantDelete_marksTheKbForReindex() {
        KnowledgeBaseEntity kb = shared();
        doThrow(new UnsupportedFeatureException("no")).when(store).removeAll(any(Filter.class));
        doThrow(new UnsupportedFeatureException("no")).when(store).removeAll(anyCollection());
        when(store.search(any())).thenReturn(new dev.langchain4j.store.embedding.EmbeddingSearchResult<>(List.of(
                new dev.langchain4j.store.embedding.EmbeddingMatch<>(0.5, "a", null, TextSegment.from("t")))));
        KnowledgeBaseEntity current = shared();
        when(knowledgeBaseRepository.findById(kb.getId())).thenReturn(Optional.of(current));

        service.sourceDeleted(kb, UUID.randomUUID());

        assertTrue(current.isNeedsReindex());
        verify(knowledgeBaseRepository).save(current);
    }

    @Test
    void neverIndexedKb_touchesNoStore() {
        KnowledgeBaseEntity kb = KnowledgeBaseEntity.builder().id(UUID.randomUUID()).vectorDatabaseId(UUID.randomUUID()).build();
        assertEquals(KbVectorRemoval.Outcome.REMOVED, service.removeSourceVectors(kb, UUID.randomUUID()));
        verify(retrieval, never()).storeFor(any(), any(Integer.class), any());
    }

    @Test
    void knowledgeBaseDeleted_builtIn_dropsItsTable_sharedRemovesByKbFilter() {
        String table = "kb_vectors_" + UUID.randomUUID().toString().replace("-", "");
        service.knowledgeBaseDeleted(KnowledgeBaseEntity.builder().id(UUID.randomUUID()).vectorStoreRef(table).build());
        verify(jdbc).execute("DROP TABLE IF EXISTS " + table);

        KnowledgeBaseEntity kb = shared();
        service.knowledgeBaseDeleted(kb);
        verify(store).removeAll(KnowledgeRetrievalService.kbFilter(kb));
    }

    @Test
    void knowledgeBaseDeleted_neverInterpolatesAnUnexpectedTableName() {
        service.knowledgeBaseDeleted(KnowledgeBaseEntity.builder().id(UUID.randomUUID()).vectorStoreRef("x; DROP TABLE users").build());
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void retrievalDropsMatchesOfDeletedSources() {
        String live = UUID.randomUUID().toString();
        Content fromLive = Content.from(TextSegment.from("a", new Metadata().put("sourceId", live)));
        Content fromDeleted = Content.from(TextSegment.from("b", new Metadata().put("sourceId", UUID.randomUUID().toString())));
        Content untagged = Content.from(TextSegment.from("c"));

        List<Content> kept = KnowledgeRetrievalService.dropDeletedSources(List.of(fromLive, fromDeleted, untagged), Set.of(live));

        assertEquals(List.of(fromLive, untagged), kept);
        assertFalse(kept.contains(fromDeleted));
    }
}
