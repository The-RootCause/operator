package com.platform.application.modelconfig;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.mapper.ModelConfigMapper;
import com.platform.persistence.jpa.mapper.ModelConfigMapperImpl;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Save-time validation coverage for the fallback-model-chains feature (see
 * {@link ModelConfigQueryService}'s class javadoc): a {@code fallbackModelConfigId} that doesn't
 * exist, isn't in the same project, or would create a cycle (direct self-reference or a
 * multi-hop {@code A -> B -> A}) must be rejected with {@link IllegalArgumentException} — mapped to
 * a 400 by {@code GlobalExceptionHandler} per this codebase's convention (`backend/CLAUDE.md`'s "No
 * global exception handler" section). No test-container/embedded-Postgres infra exists in this
 * module (see {@code GitChangeProposalServiceTest}'s own javadoc for the same note) — exercised
 * here as a plain unit with {@link ModelConfigRepository} mocked via Mockito, real
 * {@link ModelConfigMapperImpl} for entity&harr;domain mapping (so a forgotten field isn't
 * accidentally masked by a further mock).
 */
class ModelConfigQueryServiceTest {

    private ModelConfigRepository modelConfigRepository;
    private ModelConfigQueryService service;
    private final UUID projectId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        modelConfigRepository = mock(ModelConfigRepository.class);
        ProjectRepository projectRepository = mock(ProjectRepository.class);
        AuditService auditService = mock(AuditService.class);
        ModelConfigMapper mapper = new ModelConfigMapperImpl();
        when(projectRepository.findById(any())).thenReturn(Optional.empty());
        service = new ModelConfigQueryService(
                modelConfigRepository, mapper, projectRepository, auditService,
                new ObjectMapper(), com.platform.application.TestProviders.empty());
        // save(...) just echoes back whatever entity was passed in, id included if already set.
        when(modelConfigRepository.save(any())).thenAnswer(invocation -> {
            ModelConfigEntity entity = invocation.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            return entity;
        });
    }

    private ModelConfigEntity existingEntity(UUID id, UUID projectId, UUID fallbackModelConfigId) {
        return ModelConfigEntity.builder()
                .id(id)
                .projectId(projectId)
                .provider(Provider.OPENAI)
                .modelName("gpt-4o")
                .fallbackModelConfigId(fallbackModelConfigId)
                .maxRetries(3)
                .retryInitialDelayMs(500)
                .retryBackoffMultiplier(2.0)
                .build();
    }

    @Test
    void createWithNoFallbackSucceeds() {
        ModelConfig created = service.create(
                projectId, Provider.OPENAI, "gpt-4o", null, null, null, 3, 500, 2.0, "user-1");
        assertEquals(3, created.maxRetries());
    }

    @Test
    void createRejectsSelfReferentialFallback() {
        // A brand-new create has no id yet, so a self-reference can only be caught if the client
        // somehow already knows its own future id — but the direct-fallback-to-nonexistent-id path
        // below is the realistic create-time case; this covers update's self-reference instead.
        UUID id = UUID.randomUUID();
        when(modelConfigRepository.findById(id)).thenReturn(Optional.of(existingEntity(id, projectId, null)));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> service.update(
                id, projectId, Provider.OPENAI, "gpt-4o", null, null, id, 3, 500, 2.0, "user-1"));
        assertEquals(true, error.getMessage().contains("own fallback"));
    }

    @Test
    void createRejectsFallbackToNonExistentModelConfig() {
        UUID missingId = UUID.randomUUID();
        when(modelConfigRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class, () -> service.create(
                projectId, Provider.OPENAI, "gpt-4o", null, null, missingId, 3, 500, 2.0, "user-1"));
    }

    @Test
    void updateRejectsFallbackInADifferentProject() {
        UUID id = UUID.randomUUID();
        UUID otherProjectId = UUID.randomUUID();
        UUID fallbackId = UUID.randomUUID();
        when(modelConfigRepository.findById(id)).thenReturn(Optional.of(existingEntity(id, projectId, null)));
        when(modelConfigRepository.findById(fallbackId))
                .thenReturn(Optional.of(existingEntity(fallbackId, otherProjectId, null)));

        assertThrows(IllegalArgumentException.class, () -> service.update(
                id, projectId, Provider.OPENAI, "gpt-4o", null, null, fallbackId, 3, 500, 2.0, "user-1"));
    }

    @Test
    void updateRejectsDirectTwoHopCycle() {
        // A -> B, and B already points back to A. Saving A's fallback as B must be rejected.
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        when(modelConfigRepository.findById(aId)).thenReturn(Optional.of(existingEntity(aId, projectId, null)));
        when(modelConfigRepository.findById(bId)).thenReturn(Optional.of(existingEntity(bId, projectId, aId)));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> service.update(
                aId, projectId, Provider.OPENAI, "gpt-4o", null, null, bId, 3, 500, 2.0, "user-1"));
        assertEquals(true, error.getMessage().contains("cycle"));
    }

    @Test
    void updateRejectsThreeHopCycle() {
        // Saving A -> B, where B -> C -> A already exists, closing a 3-hop cycle.
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        UUID cId = UUID.randomUUID();
        when(modelConfigRepository.findById(aId)).thenReturn(Optional.of(existingEntity(aId, projectId, null)));
        when(modelConfigRepository.findById(bId)).thenReturn(Optional.of(existingEntity(bId, projectId, cId)));
        when(modelConfigRepository.findById(cId)).thenReturn(Optional.of(existingEntity(cId, projectId, aId)));

        assertThrows(IllegalArgumentException.class, () -> service.update(
                aId, projectId, Provider.OPENAI, "gpt-4o", null, null, bId, 3, 500, 2.0, "user-1"));
    }

    @Test
    void updateAcceptsAValidNonCyclicFallbackChain() {
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        when(modelConfigRepository.findById(aId)).thenReturn(Optional.of(existingEntity(aId, projectId, null)));
        when(modelConfigRepository.findById(bId)).thenReturn(Optional.of(existingEntity(bId, projectId, null)));

        Optional<ModelConfig> result = service.update(
                aId, projectId, Provider.OPENAI, "gpt-4o", null, null, bId, 3, 500, 2.0, "user-1");
        assertEquals(bId, result.orElseThrow().fallbackModelConfigId());
    }

    @Test
    void rejectsOutOfRangeMaxRetries() {
        assertThrows(IllegalArgumentException.class, () -> service.create(
                projectId, Provider.OPENAI, "gpt-4o", null, null, null, 0, 500, 2.0, "user-1"));
    }

    @Test
    void rejectsSubOneRetryBackoffMultiplier() {
        assertThrows(IllegalArgumentException.class, () -> service.create(
                projectId, Provider.OPENAI, "gpt-4o", null, null, null, 3, 500, 0.5, "user-1"));
    }

    /** The agent model picker's {@code ?purpose=chat} list drops embedding-only configs. */
    @Test
    void listChatCapableByProject_dropsEmbeddingModelsByKindAndByNameWhenKindIsUnset() {
        ModelConfigEntity chat = existingEntity(UUID.randomUUID(), projectId, null);
        chat.setKind("CHAT_TOOLS");
        ModelConfigEntity reasoning = existingEntity(UUID.randomUUID(), projectId, null);
        reasoning.setKind("REASONING");
        ModelConfigEntity embeddingByKind = existingEntity(UUID.randomUUID(), projectId, null);
        embeddingByKind.setModelName("text-embedding-3-small");
        embeddingByKind.setKind("EMBEDDING");
        ModelConfigEntity embeddingByName = existingEntity(UUID.randomUUID(), projectId, null);
        embeddingByName.setProvider(Provider.OLLAMA);
        embeddingByName.setModelName("nomic-embed-text:latest");
        ModelConfigEntity legacyChat = existingEntity(UUID.randomUUID(), projectId, null);
        legacyChat.setModelName("llama3.3");
        when(modelConfigRepository.findByProjectId(projectId))
                .thenReturn(java.util.List.of(chat, reasoning, embeddingByKind, embeddingByName, legacyChat));

        java.util.List<UUID> ids = service.listChatCapableByProject(projectId).stream().map(ModelConfig::id).toList();

        assertEquals(java.util.List.of(chat.getId(), reasoning.getId(), legacyChat.getId()), ids);
    }
}
