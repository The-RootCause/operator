package com.platform.application.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.function.FunctionDefinitions;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedFunction;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Functions ({@code functions/<slug>/function.yaml}, docs/functions.md). */
@Component
public class FunctionDefinitionType extends AbstractDefinitionType {

    public FunctionDefinitionType(DefinitionRepositories repos) {
        super(DefinitionKinds.FUNCTION, repos);
    }

    @Override
    public Set<String> filePaths(UUID environmentId) {
        return repos.functions.findByEnvironmentId(environmentId).stream().map(FunctionEntity::getFilePath).collect(Collectors.toSet());
    }

    @Override
    public boolean deleteByFilePath(UUID environmentId, String filePath) {
        return repos.functions.findByEnvironmentIdAndFilePath(environmentId, filePath)
                .map(entity -> { repos.functions.delete(entity); return true; }).orElse(false);
    }

    @Override
    public Optional<String> filePathOf(UUID entityId) {
        return repos.functions.findById(entityId).map(FunctionEntity::getFilePath);
    }

    @Override
    public void upsert(UUID environmentId, ParsedEntity parsedEntity, String commitSha) {
        ParsedFunction parsed = (ParsedFunction) parsedEntity;
        FunctionEntity entity = repos.functions.findByEnvironmentIdAndSlug(environmentId, parsed.slug())
                .orElseGet(() -> FunctionEntity.builder().environmentId(environmentId).slug(parsed.slug()).build());
        entity.setFilePath(parsed.filePath());
        // Step model references are slugs in function.yaml; the index keeps ids (an unknown slug is
        // kept as written, so the validator reports it).
        UUID projectId = repos.projectIdOf(environmentId);
        JsonNode definition = FunctionDefinitions.mapModelConfigRefs(repos.objectMapper.valueToTree(parsed.definition()), ref -> {
            UUID id = repos.resolveModelConfigRef(projectId, ref);
            return id == null ? ref : id.toString();
        });
        FunctionDefinitions.apply(repos.objectMapper, entity, FunctionDefinitions.normalized(repos.objectMapper, definition, parsed.slug()));
        markSynced(entity.getPendingPrUrl(), entity.getSourceBlobSha(), commitSha, parsed.blobSha(),
                entity::setSourceCommitSha, entity::setSourceBlobSha, entity::setSyncStatus, entity::setPendingPrUrl);
        entity.setUpdatedAt(Instant.now());
        repos.functions.save(entity);
    }

    @Override
    public List<String> versionLines(UUID environmentId) {
        return repos.functions.findByEnvironmentId(environmentId).stream()
                .map(f -> versionLine("function", f.getId(), f.getSourceBlobSha(), f.getUpdatedAt())).toList();
    }

    @Override
    public Map<String, UUID> idsByPath(UUID environmentId) {
        Map<String, UUID> out = new HashMap<>();
        repos.functions.findByEnvironmentId(environmentId).forEach(e -> out.put(e.getFilePath(), e.getId()));
        return out;
    }
}
