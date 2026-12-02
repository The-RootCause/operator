package com.platform.application.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.knowledge.KbSourceReconciler;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.sync.ParsedKbSource;
import com.platform.sync.ParsedKnowledgeBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Audit #4: a kb.yaml sync applies {@code embedding_model} and reconciles {@code sources}. */
class ConfigEntityUpsertKnowledgeBaseTest {

    private static final UUID ENV = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();

    private KnowledgeBaseRepository kbs;
    private ModelConfigRepository models;
    private KbSourceReconciler reconciler;
    private ConfigEntityUpsertService service;
    private com.platform.application.definition.DefinitionRepositories repos;
    private KnowledgeBaseEntity existing;
    private final com.platform.application.TestProviders.Settable<KbSourceReconciler> reconcilers =
            com.platform.application.TestProviders.settable();
    private final UUID oldModel = UUID.randomUUID();
    private final UUID newModel = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        kbs = mock(KnowledgeBaseRepository.class);
        models = mock(ModelConfigRepository.class);
        reconciler = mock(KbSourceReconciler.class);
        EnvironmentRepository envs = mock(EnvironmentRepository.class);
        when(envs.findById(ENV)).thenReturn(Optional.of(EnvironmentEntity.builder().id(ENV).projectId(PROJECT).build()));
        reconcilers.set(reconciler);
        repos = com.platform.application.definition.DefinitionTypesFixture.repos(null, null, kbs, null, null, null, null, null, null, envs,
                null, new ObjectMapper(), com.platform.application.TestProviders.empty(), reconcilers,
                com.platform.application.TestProviders.of(new com.platform.application.modelconfig.ModelConfigRefs(models)));
        service = new ConfigEntityUpsertService(com.platform.application.definition.DefinitionTypesFixture.registry(repos),
                mock(AgentRepository.class));
        existing = KnowledgeBaseEntity.builder().id(UUID.randomUUID()).environmentId(ENV).slug("faq").embeddingModelConfigId(oldModel).build();
        when(kbs.findByEnvironmentIdAndSlug(ENV, "faq")).thenReturn(Optional.of(existing));
        when(kbs.save(any(KnowledgeBaseEntity.class))).thenAnswer(i -> i.getArgument(0));
        ModelConfigEntity model = ModelConfigEntity.builder().id(newModel).projectId(PROJECT).build();
        when(models.findById(newModel)).thenReturn(Optional.of(model));
        when(models.findById(oldModel)).thenReturn(Optional.of(ModelConfigEntity.builder().id(oldModel).projectId(PROJECT).build()));
        when(models.findByProjectIdAndSlug(PROJECT, "embed-large")).thenReturn(Optional.of(model));
    }

    private static ParsedKnowledgeBase kb(String embeddingRef, List<ParsedKbSource> sources) {
        return new ParsedKnowledgeBase(UUID.randomUUID().toString(), "knowledge/faq/kb.yaml", "b", "faq", embeddingRef,
                Map.of(), null, null, Map.of(), sources);
    }

    @Test
    void embeddingModelIsAppliedAndAChangeMarksReindex() {
        service.upsert(ENV, kb(newModel.toString(), null), "sha");
        assertThat(existing.getEmbeddingModelConfigId()).isEqualTo(newModel);
        assertThat(existing.isNeedsReindex()).isTrue();
    }

    @Test
    void unknownEmbeddingModelKeepsTheCurrentOne() {
        service.upsert(ENV, kb(UUID.randomUUID().toString(), null), "sha");
        assertThat(existing.getEmbeddingModelConfigId()).isEqualTo(oldModel);
        assertThat(existing.isNeedsReindex()).isFalse();
    }

    @Test
    void declaredSourcesAreReconciledUndeclaredAreNot() {
        List<ParsedKbSource> sources = List.of(new ParsedKbSource("url", "https://docs.example.test/faq", null));
        service.upsert(ENV, kb(oldModel.toString(), sources), "sha");
        verify(reconciler).reconcile(existing, sources);

        KbSourceReconciler fresh = mock(KbSourceReconciler.class);
        reconcilers.set(fresh);
        service.upsert(ENV, kb(oldModel.toString(), null), "sha");
        verify(fresh, never()).reconcile(any(), any());
    }

    @Test
    void embeddingModelSlugResolvesInTheProject() {
        service.upsert(ENV, kb("embed-large", null), "sha");
        assertThat(existing.getEmbeddingModelConfigId()).isEqualTo(newModel);
    }

    /** Audit #5: the merge sync (new content) clears the pending PR; a sync of unchanged content keeps it. */
    @Test
    void pendingPullRequestMarkerClearsOnlyWhenContentChanges() {
        existing.setPendingPrUrl("https://git.example.test/pr/4");
        existing.setSourceBlobSha("b");
        service.upsert(ENV, kb(oldModel.toString(), null), "sha-1"); // blob "b" again: PR still open
        assertThat(existing.getPendingPrUrl()).isEqualTo("https://git.example.test/pr/4");
        assertThat(existing.getSyncStatus()).isEqualTo(com.platform.domain.SyncStatus.DIRTY);

        ParsedKnowledgeBase merged = new ParsedKnowledgeBase(UUID.randomUUID().toString(), "knowledge/faq/kb.yaml", "b-merged",
                "faq", oldModel.toString(), Map.of(), null, null, Map.of(), null);
        service.upsert(ENV, merged, "sha-2");
        assertThat(existing.getPendingPrUrl()).isNull();
        assertThat(existing.getSyncStatus()).isEqualTo(com.platform.domain.SyncStatus.CLEAN);
    }
}
