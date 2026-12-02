package com.platform.application.agent;

import com.platform.application.modelconfig.ModelConfigQueryService;
import com.platform.application.modelconfig.ModelConfigRefs;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Default {@link ModelConfigRefResolver}: a UUID reference is looked up by id; any other reference goes
 * resolves by model config slug ({@code model_configs.slug}, the portable reference git definitions use)
 * in the project, then platform-wide — or not at all when {@link ModelConfigRefs} isn't available.
 * Either way the config must be
 * chat-capable ({@link ModelConfigQueryService#isChatCapable}) and belong to the project or be
 * platform-wide.
 */
@Component
public class ProjectChatModelRefResolver implements ModelConfigRefResolver {

    private final ModelConfigRepository modelConfigRepository;
    /** Optional: slug lookup for references that aren't ids. */
    private final ObjectProvider<ModelConfigRefs> modelConfigRefs;

    public ProjectChatModelRefResolver(ModelConfigRepository modelConfigRepository,
                                       ObjectProvider<ModelConfigRefs> modelConfigRefs) {
        this.modelConfigRepository = modelConfigRepository;
        this.modelConfigRefs = modelConfigRefs;
    }

    @Override
    public Optional<UUID> resolveChatModel(String reference, UUID projectId) {
        if (reference == null || reference.isBlank()) {
            return Optional.empty();
        }
        Optional<ModelConfigEntity> config;
        UUID id = parse(reference.trim());
        config = id != null ? modelConfigRepository.findById(id) : bySlug(reference.trim(), projectId);
        return config
                .filter(mc -> mc.getProjectId() == null || mc.getProjectId().equals(projectId))
                .filter(ModelConfigQueryService::isChatCapable)
                .map(ModelConfigEntity::getId);
    }

    private Optional<ModelConfigEntity> bySlug(String reference, UUID projectId) {
        ModelConfigRefs refs = modelConfigRefs.getIfAvailable();
        return refs == null ? Optional.empty() : refs.resolve(projectId, reference);
    }

    private static UUID parse(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
