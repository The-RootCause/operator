package com.platform.application.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedTool;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** Tools ({@code tools/<slug>/tool.yaml}). */
@Component
public class ToolDefinitionType extends AbstractDefinitionType {

    public ToolDefinitionType(DefinitionRepositories repos) {
        super(DefinitionKinds.TOOL, repos);
    }

    @Override
    public Set<String> filePaths(UUID environmentId) {
        return repos.tools.findByEnvironmentId(environmentId).stream().map(ToolEntity::getFilePath).collect(Collectors.toSet());
    }

    @Override
    public boolean deleteByFilePath(UUID environmentId, String filePath) {
        return repos.tools.findByEnvironmentIdAndFilePath(environmentId, filePath)
                .map(entity -> { repos.tools.delete(entity); return true; }).orElse(false);
    }

    @Override
    public Optional<String> filePathOf(UUID entityId) {
        return repos.tools.findById(entityId).map(ToolEntity::getFilePath);
    }

    @Override
    public void upsert(UUID environmentId, ParsedEntity parsedEntity, String commitSha) {
        ParsedTool parsed = (ParsedTool) parsedEntity;
        ToolEntity entity = repos.tools.findByEnvironmentIdAndSlug(environmentId, parsed.slug())
                .orElseGet(() -> ToolEntity.builder().environmentId(environmentId).slug(parsed.slug()).build());
        entity.setFilePath(parsed.filePath());
        entity.setKind(parsed.kind());
        entity.setDescription(parsed.description());
        entity.setJsonSchema(repos.objectMapper.valueToTree(parsed.jsonSchema()));
        entity.setImplementationBinding(repos.objectMapper.valueToTree(parsed.implementationBinding()));
        entity.setParamBindings(repos.objectMapper.valueToTree(parsed.paramBindings()));
        entity.setTriggerGuidance(parsed.triggerGuidance());
        markSynced(entity.getPendingPrUrl(), entity.getSourceBlobSha(), commitSha, parsed.blobSha(),
                entity::setSourceCommitSha, entity::setSourceBlobSha, entity::setSyncStatus, entity::setPendingPrUrl);
        entity.setUpdatedAt(Instant.now());
        repos.tools.save(entity);
    }

    @Override
    public List<String> versionLines(UUID environmentId) {
        return repos.tools.findByEnvironmentId(environmentId).stream()
                .map(t -> versionLine("tool", t.getId(), t.getSourceBlobSha(), t.getUpdatedAt())).toList();
    }

    @Override
    public Map<String, UUID> idsByPath(UUID environmentId) {
        Map<String, UUID> out = new HashMap<>();
        repos.tools.findByEnvironmentId(environmentId).forEach(e -> out.put(e.getFilePath(), e.getId()));
        return out;
    }
}
