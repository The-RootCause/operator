package com.platform.application.tool;

import com.platform.domain.Tool;
import com.platform.persistence.jpa.mapper.ToolMapper;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Thin read pass-through over {@code tools}, returning the {@code platform-domain} record directly. */
@Service
public class ToolQueryService {

    private final ToolRepository toolRepository;
    private final ToolMapper toolMapper;

    public ToolQueryService(ToolRepository toolRepository, ToolMapper toolMapper) {
        this.toolRepository = toolRepository;
        this.toolMapper = toolMapper;
    }

    public List<Tool> listByEnvironment(UUID environmentId) {
        return toolRepository.findByEnvironmentId(environmentId).stream().map(toolMapper::toDomain).toList();
    }

    public Optional<Tool> get(UUID environmentId, UUID toolId) {
        return toolRepository.findById(toolId)
                .filter(entity -> entity.getEnvironmentId().equals(environmentId))
                .map(toolMapper::toDomain);
    }
}
