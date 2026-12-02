package com.platform.application.modelconfig;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.function.FunctionDefinitions;
import com.platform.application.knowledge.RetrievalSettingsResolver;
import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Audit #3: model configs are referenced by a project-unique slug in git, ids still accepted. */
class ModelConfigRefsTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID OTHER_PROJECT = UUID.randomUUID();

    private ModelConfigRepository repository;
    private ModelConfigRefs refs;
    private ModelConfigEntity chat;
    private ModelConfigEntity shared;
    private ModelConfigEntity foreign;

    @BeforeEach
    void setUp() {
        repository = mock(ModelConfigRepository.class);
        refs = new ModelConfigRefs(repository);
        chat = ModelConfigEntity.builder().id(UUID.randomUUID()).projectId(PROJECT).slug("chat-default").modelName("Chat Default").build();
        shared = ModelConfigEntity.builder().id(UUID.randomUUID()).projectId(null).slug("shared-embed").build();
        foreign = ModelConfigEntity.builder().id(UUID.randomUUID()).projectId(OTHER_PROJECT).slug("chat-default").build();
        for (ModelConfigEntity mc : new ModelConfigEntity[] {chat, shared, foreign}) {
            when(repository.findById(mc.getId())).thenReturn(Optional.of(mc));
        }
        when(repository.findByProjectIdAndSlug(any(), anyString())).thenReturn(Optional.empty());
        when(repository.findByProjectIdIsNullAndSlug(anyString())).thenReturn(Optional.empty());
        when(repository.findByProjectIdAndSlug(PROJECT, "chat-default")).thenReturn(Optional.of(chat));
        when(repository.findByProjectIdAndSlug(OTHER_PROJECT, "chat-default")).thenReturn(Optional.of(foreign));
        when(repository.findByProjectIdIsNullAndSlug("shared-embed")).thenReturn(Optional.of(shared));
    }

    @Test
    void resolvesSlugsAndLegacyIdsInsideTheProject() {
        assertThat(refs.resolveId(PROJECT, "chat-default")).contains(chat.getId());
        assertThat(refs.resolveId(OTHER_PROJECT, "chat-default")).contains(foreign.getId());
        assertThat(refs.resolveId(PROJECT, "shared-embed")).contains(shared.getId());
        assertThat(refs.resolveId(PROJECT, chat.getId().toString())).contains(chat.getId());
        // Another project's id never resolves.
        assertThat(refs.resolveId(PROJECT, foreign.getId().toString())).isEmpty();
        assertThat(refs.resolveId(PROJECT, "missing")).isEmpty();
    }

    @Test
    void writesSlugsForIds() {
        assertThat(refs.refFor(chat.getId())).isEqualTo("chat-default");
        assertThat(refs.refFor(chat.getId().toString())).isEqualTo("chat-default");
        assertThat(refs.refFor("already-a-slug")).isEqualTo("already-a-slug");
        UUID unknown = UUID.randomUUID();
        assertThat(refs.refFor(unknown)).isEqualTo(unknown.toString());
    }

    @Test
    void uniqueSlugSuffixesAndValidation() {
        assertThat(refs.uniqueSlug(PROJECT, "Chat Default", null)).isEqualTo("chat-default-2");
        assertThat(refs.uniqueSlug(PROJECT, "Chat Default", chat.getId())).isEqualTo("chat-default");
        assertThat(ModelConfigRefs.slugify("  GPT 4o / mini ")).isEqualTo("gpt-4o-mini");
        assertThatThrownBy(() -> refs.requireAvailable(PROJECT, "Bad Slug", null)).isInstanceOf(InvalidFieldException.class);
        assertThatThrownBy(() -> refs.requireAvailable(PROJECT, "chat-default", null)).isInstanceOf(FieldConflictException.class);
        assertThat(refs.requireAvailable(PROJECT, "chat-default", chat.getId())).isEqualTo("chat-default");
    }

    @Test
    void functionStepReferencesMapBothWays() throws Exception {
        ObjectMapper json = new ObjectMapper();
        var definition = json.readTree("{\"steps\":[{\"type\":\"llm\",\"modelConfig\":\"" + chat.getId()
                + "\"},{\"type\":\"branch\",\"cases\":[{\"steps\":[{\"modelConfig\":\"" + chat.getId() + "\"}]}]}]}");

        var written = FunctionDefinitions.mapModelConfigRefs(definition, refs::refFor);
        assertThat(written.toString()).contains("\"modelConfig\":\"chat-default\"").doesNotContain(chat.getId().toString());
        var read = FunctionDefinitions.mapModelConfigRefs(written,
                ref -> refs.resolveId(PROJECT, ref).map(UUID::toString).orElse(ref));
        assertThat(read).isEqualTo(definition);
    }

    @Test
    void kbRetrievalLlmRerankModelIsASlugInYaml() throws Exception {
        var retrieval = new ObjectMapper().readTree("{\"llmRerankModelConfigId\":\"" + chat.getId() + "\"}");
        Map<String, Object> yaml = RetrievalSettingsResolver.toYaml(retrieval, id -> null, refs::refFor);
        assertThat(yaml).containsEntry("llm_rerank_model", "chat-default");
        var back = RetrievalSettingsResolver.fromYaml(yaml, slug -> null,
                ref -> refs.resolveId(PROJECT, ref).orElse(null), unresolved -> { });
        assertThat(back).isEqualTo(retrieval);
        // A legacy id still reads back.
        var legacy = RetrievalSettingsResolver.fromYaml(Map.of("llm_rerank_model", chat.getId().toString()), slug -> null,
                ref -> refs.resolveId(PROJECT, ref).orElse(null), unresolved -> { });
        assertThat(legacy).isEqualTo(retrieval);
    }
}
