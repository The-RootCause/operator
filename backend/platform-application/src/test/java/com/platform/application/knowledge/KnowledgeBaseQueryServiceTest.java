package com.platform.application.knowledge;

import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.repository.KbDocumentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link KnowledgeBaseQueryService#findForEnvironment} backs {@code GET .../knowledge-base}: it
 * must be a pure read. An environment without a knowledge base gets an empty result, never a
 * newly created one.
 */
class KnowledgeBaseQueryServiceTest {

    private static final UUID ENV_ID = UUID.randomUUID();

    private KnowledgeBaseRepository knowledgeBaseRepository;
    private KbSourceRepository kbSourceRepository;
    private KnowledgeBaseQueryService service;

    @BeforeEach
    void setUp() {
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        kbSourceRepository = mock(KbSourceRepository.class);
        service = new KnowledgeBaseQueryService(knowledgeBaseRepository, kbSourceRepository,
                mock(KbDocumentRepository.class), null, null);
    }

    @Test
    void findForEnvironment_returnsEmptyAndWritesNothingWhenTheEnvironmentHasNoKnowledgeBase() {
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of());

        Optional<KnowledgeBaseDetail> result = service.findForEnvironment(ENV_ID);

        assertTrue(result.isEmpty());
        verify(knowledgeBaseRepository, never()).save(any());
    }

    @Test
    void findForEnvironment_returnsTheExistingKnowledgeBase() {
        KnowledgeBaseEntity kb = kb("docs", Instant.now());
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(kb));

        assertEquals(kb.getId(), service.findForEnvironment(ENV_ID).orElseThrow().id());
        verify(knowledgeBaseRepository, never()).save(any());
    }

    @Test
    void findForEnvironment_returnsTheOldestWhenLegacyDataHoldsSeveral() {
        KnowledgeBaseEntity older = kb("older", Instant.now().minusSeconds(3600));
        KnowledgeBaseEntity newer = kb("newer", Instant.now());
        when(knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(newer, older));

        assertEquals(older.getId(), service.findForEnvironment(ENV_ID).orElseThrow().id());
    }

    private static KnowledgeBaseEntity kb(String slug, Instant updatedAt) {
        return KnowledgeBaseEntity.builder()
                .id(UUID.randomUUID()).environmentId(ENV_ID).slug(slug).filePath("knowledge/" + slug + "/kb.yaml")
                .syncStatus(SyncStatus.CLEAN).updatedAt(updatedAt)
                .build();
    }
}
