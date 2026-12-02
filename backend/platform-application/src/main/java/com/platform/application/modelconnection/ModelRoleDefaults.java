package com.platform.application.modelconnection;

import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Role semantics of language-model connections (contract v2 §1): an agent created without a model
 * gets the project's {@code DEFAULT_CHAT} model; a knowledge base created without an embedding model
 * gets the project's {@code DEFAULT_EMBEDDING} model. Read by {@code AgentDefinitionWriter}
 * ({@code proposeNewAgent}, which covers the auto-provisioned Oracle agent too) and
 * {@code KnowledgeBaseDefinitionWriter} ({@code defaultEmbeddingModelConfigId}). Deliberately tiny, depending only on the model-config
 * repository, so the git-write service doesn't pull in the whole connection stack.
 */
@Component
public class ModelRoleDefaults {

    private final ModelConfigRepository modelConfigRepository;

    public ModelRoleDefaults(ModelConfigRepository modelConfigRepository) {
        this.modelConfigRepository = modelConfigRepository;
    }

    public Optional<UUID> defaultChatModelConfigId(UUID projectId) {
        return byRole(projectId, ModelConnectionService.ROLE_DEFAULT_CHAT);
    }

    public Optional<UUID> defaultEmbeddingModelConfigId(UUID projectId) {
        return byRole(projectId, ModelConnectionService.ROLE_DEFAULT_EMBEDDING);
    }

    private Optional<UUID> byRole(UUID projectId, String role) {
        if (projectId == null) {
            return Optional.empty();
        }
        return modelConfigRepository.findByProjectIdAndRole(projectId, role).stream()
                .map(ModelConfigEntity::getId).findFirst();
    }
}
