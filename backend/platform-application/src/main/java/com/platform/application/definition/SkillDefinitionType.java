package com.platform.application.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.SkillEntity;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedSkill;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** Skills ({@code skills/<slug>/SKILL.md} + {@code references/*.md}, docs/skills.md). */
@Component
public class SkillDefinitionType extends AbstractDefinitionType {

    public SkillDefinitionType(DefinitionRepositories repos) {
        super(DefinitionKinds.SKILL, repos);
    }

    @Override
    public Set<String> filePaths(UUID environmentId) {
        return repos.skills.findByEnvironmentIdOrderBySlugAsc(environmentId).stream().map(SkillEntity::getFilePath)
                .collect(Collectors.toSet());
    }

    @Override
    public boolean deleteByFilePath(UUID environmentId, String filePath) {
        return repos.skills.findByEnvironmentIdAndFilePath(environmentId, filePath)
                .map(entity -> { repos.skills.delete(entity); return true; }).orElse(false);
    }

    @Override
    public Optional<String> filePathOf(UUID entityId) {
        return repos.skills.findById(entityId).map(SkillEntity::getFilePath);
    }

    @Override
    public void upsert(UUID environmentId, ParsedEntity parsedEntity, String commitSha) {
        ParsedSkill parsed = (ParsedSkill) parsedEntity;
        SkillEntity entity = repos.skills.findByEnvironmentIdAndSlug(environmentId, parsed.slug())
                .orElseGet(() -> SkillEntity.builder().environmentId(environmentId).slug(parsed.slug()).build());
        applyParsed(entity, parsed);
        markSynced(entity.getPendingPrUrl(), entity.getSourceBlobSha(), commitSha, parsed.blobSha(),
                entity::setSourceCommitSha, entity::setSourceBlobSha, entity::setSyncStatus, entity::setPendingPrUrl);
        entity.setUpdatedAt(Instant.now());
        repos.skills.save(entity);
    }

    /** Copies a parsed skill's fields onto the row (slug and sync bookkeeping excluded). */
    public void applyParsed(SkillEntity entity, ParsedSkill parsed) {
        entity.setFilePath(kind().filePath(parsed.slug()));
        entity.setName(parsed.name() == null || parsed.name().isBlank() ? parsed.slug() : parsed.name());
        entity.setDescription(parsed.description() == null ? "" : parsed.description());
        entity.setAllowedTools(repos.objectMapper.valueToTree(parsed.allowedTools()));
        entity.setFrontmatter(repos.objectMapper.valueToTree(parsed.frontmatter()));
        entity.setBody(parsed.body());
        entity.setReferenceFiles(repos.objectMapper.valueToTree(parsed.references()));
    }

    /** The row as a parsed skill (the git document it serializes to). */
    public ParsedSkill toParsed(SkillEntity entity, String id) {
        return new ParsedSkill(id, entity.getFilePath(), entity.getSourceBlobSha(), entity.getSlug(), entity.getName(),
                entity.getDescription(), allowedTools(entity), frontmatter(entity), entity.getBody(), references(entity));
    }

    public static List<String> allowedTools(SkillEntity entity) {
        List<String> out = new ArrayList<>();
        if (entity.getAllowedTools() != null) {
            entity.getAllowedTools().forEach(n -> out.add(n.asText()));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> frontmatter(SkillEntity entity) {
        return entity.getFrontmatter() == null || !entity.getFrontmatter().isObject() ? new LinkedHashMap<>()
                : repos.objectMapper.convertValue(entity.getFrontmatter(), LinkedHashMap.class);
    }

    public static Map<String, String> references(SkillEntity entity) {
        Map<String, String> out = new TreeMap<>();
        if (entity.getReferenceFiles() != null && entity.getReferenceFiles().isObject()) {
            entity.getReferenceFiles().fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asText()));
        }
        return out;
    }

    @Override
    public List<String> versionLines(UUID environmentId) {
        return repos.skills.findByEnvironmentIdOrderBySlugAsc(environmentId).stream()
                .map(s -> versionLine("skill", s.getId(), s.getSourceBlobSha(), s.getUpdatedAt())).toList();
    }

    @Override
    public Map<String, UUID> idsByPath(UUID environmentId) {
        Map<String, UUID> out = new HashMap<>();
        repos.skills.findByEnvironmentIdOrderBySlugAsc(environmentId).forEach(e -> out.put(e.getFilePath(), e.getId()));
        return out;
    }
}
