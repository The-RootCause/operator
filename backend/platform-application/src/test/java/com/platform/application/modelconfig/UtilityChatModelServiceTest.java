package com.platform.application.modelconfig;

import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.domain.Provider;
import com.platform.langchain4j.assembly.ChatModelFactory;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.mapper.ModelConfigMapper;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Utility model choice used by translation and query rewrite: explicit setting, else cheapest non-reasoning. */
class UtilityChatModelServiceTest {

    private static ModelConfigEntity config(Provider provider, String name) {
        return config(provider, name, null);
    }

    private static ModelConfigEntity config(Provider provider, String name, String kind) {
        ModelConfigEntity e = new ModelConfigEntity();
        e.setId(UUID.randomUUID());
        e.setProvider(provider);
        e.setModelName(name);
        e.setKind(kind);
        return e;
    }

    @Test
    void cheapestFirst_reasoningModelsExcluded_unknownPricesLast() {
        List<ModelConfigEntity> ranked = UtilityChatModelService.rankByCost(List.of(
                config(Provider.OPENAI, "gpt-4o"),
                config(Provider.OPENAI_COMPATIBLE, "some-unlisted-model"),
                config(Provider.OPENAI, "gpt-4.1-nano"),
                config(Provider.ANTHROPIC, "claude-haiku-4-5"),
                config(Provider.OPENAI, "gpt-5-nano"),           // registry: REASONING (and cheapest)
                config(Provider.OPENAI, "o4-mini"),              // registry: REASONING
                config(Provider.OLLAMA, "qwq:32b"),              // heuristic: reasoning
                config(Provider.OPENAI_COMPATIBLE, "custom-chat", "REASONING"))); // stored kind

        assertThat(ranked).extracting(ModelConfigEntity::getModelName).containsExactly(
                "gpt-4.1-nano", "claude-haiku-4-5", "gpt-4o", "some-unlisted-model");
    }

    @Test
    void reasoningHeuristic_forIdsTheRegistryDoesNotKnow() {
        for (String name : List.of("deepseek-r1:14b", "qwq-32b-preview", "acme/o3-pro", "phi-4-reasoning", "glm-4-thinking",
                "my-reasoner-v2", "gpt-5.1-codex", "vendor/magistral-medium")) {
            assertThat(UtilityChatModelService.isReasoningName(name)).as(name).isTrue();
        }
        for (String name : java.util.Arrays.asList("llama3.3:70b", "mistral-small", "qwen2.5:7b", "gpt-5-chat-latest", "phi-4", "solar-pro",
                "o-series-like", "coder-7b", null)) {
            assertThat(UtilityChatModelService.isReasoningName(name)).as(String.valueOf(name)).isFalse();
        }
        // The stored kind and the registry win over the heuristic.
        assertThat(UtilityChatModelService.isReasoningModel(config(Provider.OPENAI, "gpt-4o-mini"))).isFalse();
        assertThat(UtilityChatModelService.isReasoningModel(config(Provider.OPENAI, "o3-mini"))).isTrue();
        assertThat(UtilityChatModelService.isReasoningModel(config(Provider.OLLAMA, "plain", "REASONING"))).isTrue();
    }

    @Test
    void explicitProjectUtilityModelWins_evenAReasoningOne_andFallsBackWhenUnusable() {
        ModelConfigRepository configs = mock(ModelConfigRepository.class);
        EnvironmentRepository envs = mock(EnvironmentRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        ModelCredentialResolver credentials = mock(ModelCredentialResolver.class);
        ChatModelFactory factory = mock(ChatModelFactory.class);
        ModelConfigMapper mapper = mock(ModelConfigMapper.class);
        when(factory.createChatModel(any(), any())).thenReturn(mock(ChatModel.class));

        UUID projectId = UUID.randomUUID();
        UUID envId = UUID.randomUUID();
        EnvironmentEntity env = new EnvironmentEntity();
        env.setId(envId);
        env.setProjectId(projectId);
        when(envs.findById(envId)).thenReturn(Optional.of(env));

        ModelConfigEntity cheap = config(Provider.OPENAI, "gpt-4.1-nano");
        cheap.setProjectId(projectId);
        ModelConfigEntity chosen = config(Provider.OPENAI, "o3");
        chosen.setProjectId(projectId);
        when(configs.findByProjectId(projectId)).thenReturn(List.of(cheap, chosen));
        when(configs.findById(cheap.getId())).thenReturn(Optional.of(cheap));
        when(configs.findById(chosen.getId())).thenReturn(Optional.of(chosen));

        ProjectEntity project = new ProjectEntity();
        project.setId(projectId);
        when(projects.findById(projectId)).thenReturn(Optional.of(project));

        UtilityChatModelService service = new UtilityChatModelService(configs, envs, credentials, factory, mapper,
                projects, mock(com.platform.application.audit.AuditService.class));

        assertThat(service.utilityChatModel(envId)).get().extracting(UtilityChatModelService.ResolvedChatModel::modelName)
                .isEqualTo("gpt-4.1-nano");

        project.setUtilityModelConfigId(chosen.getId());
        assertThat(service.utilityChatModel(envId)).get().extracting(UtilityChatModelService.ResolvedChatModel::modelName)
                .isEqualTo("o3");

        // The explicit model's key doesn't resolve in this environment: automatic choice instead.
        when(credentials.resolveApiKey(chosen, envId)).thenThrow(new ModelCredentialResolver.ModelUnavailableException("disabled"));
        assertThat(service.utilityChatModel(envId)).get().extracting(UtilityChatModelService.ResolvedChatModel::modelName)
                .isEqualTo("gpt-4.1-nano");
    }
}
