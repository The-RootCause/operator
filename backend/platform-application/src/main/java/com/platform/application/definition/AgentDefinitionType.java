package com.platform.application.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.agent.RuntimeOptionsInput;
import com.platform.domain.SyncStatus;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import com.platform.langchain4j.runtime.RuntimeOptionsException;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkId;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeId;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantId;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.sync.ParsedAgent;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Agents ({@code agents/<slug>/agent.yaml}) with their relations (tool grants, KB links, subagent
 * edges). Last in the registry order: its relations reference every other type.
 */
@Component
public class AgentDefinitionType extends AbstractDefinitionType {

    public AgentDefinitionType(DefinitionRepositories repos) {
        super(DefinitionKinds.AGENT, repos);
    }

    @Override
    public Set<String> filePaths(UUID environmentId) {
        return repos.agents.findByEnvironmentId(environmentId).stream().map(AgentEntity::getFilePath).collect(Collectors.toSet());
    }

    @Override
    public boolean deleteByFilePath(UUID environmentId, String filePath) {
        return repos.agents.findByEnvironmentIdAndFilePath(environmentId, filePath)
                .map(entity -> { repos.agents.delete(entity); return true; }).orElse(false);
    }

    @Override
    public Optional<String> filePathOf(UUID entityId) {
        return repos.agents.findById(entityId).map(AgentEntity::getFilePath);
    }

    // ------------------------------------------------------------------ sync

    @Override
    public void upsert(UUID environmentId, ParsedEntity parsedEntity, String commitSha) {
        ParsedAgent parsed = (ParsedAgent) parsedEntity;
        Instant now = Instant.now();
        AgentEntity entity = repos.agents.findByEnvironmentIdAndSlug(environmentId, parsed.slug())
                .orElseGet(() -> AgentEntity.builder().environmentId(environmentId).slug(parsed.slug()).createdAt(now).build());
        entity.setFilePath(parsed.filePath());
        entity.setName(parsed.name() != null ? parsed.name() : parsed.slug());
        entity.setDescription(parsed.description());
        entity.setInstructionsText(parsed.instructionsText());
        entity.setSharedInstructionsText(blankToNull(parsed.sharedInstructionsText()));
        entity.setGuardrailsText(blankToNull(parsed.guardrailsText()));
        entity.setRuntimeOptions(runtimeOptionsFromYaml(environmentId, parsed));
        entity.setModelConfigId(modelConfigId(environmentId, parsed));
        entity.setSpec(repos.objectMapper.valueToTree(parsed));
        markSynced(entity.getPendingPrUrl(), entity.getSourceBlobSha(), commitSha, parsed.blobSha(),
                entity::setSourceCommitSha, entity::setSourceBlobSha, entity::setSyncStatus, entity::setPendingPrUrl);
        entity.setUpdatedAt(now);
        if (entity.getCreatedAt() == null) {
            entity.setCreatedAt(now);
        }
        AgentEntity saved = repos.agents.save(entity);
        reconcileRelations(saved == null ? entity : saved, parsed, true);
    }

    /**
     * agent.yaml {@code tools:}/{@code knowledge_bases:}/{@code subagents:}/{@code allow_human_handoff:}
     * → join rows. Undeclared relations (absent, or a legacy empty list) are left untouched.
     */
    public void reconcileRelations(AgentEntity entity, ParsedAgent parsed, boolean logUnresolved) {
        if (repos.agentRelations() == null || entity.getId() == null) {
            return;
        }
        List<String> unresolved = repos.agentRelations().apply(entity, parsed.tools(), parsed.knowledgeBases(),
                parsed.subagents(), parsed.allowHumanHandoff());
        if (logUnresolved && !unresolved.isEmpty()) {
            log.info("Agent {} references {} not (yet) present in environment {} — skipped for now",
                    parsed.filePath(), unresolved, entity.getEnvironmentId());
        }
    }

    /**
     * The {@code runtime:} block in canonical form. Hand-edited git content that doesn't validate is
     * stored as written (and logged): the chat runtime reads it leniently (invalid = no options), and
     * keeping it means the next UI save round-trips the author's block instead of silently dropping it.
     */
    private JsonNode runtimeOptionsFromYaml(UUID environmentId, ParsedAgent parsed) {
        if (parsed.runtime() == null || parsed.runtime().isEmpty()) {
            return null;
        }
        // Model references in the block are slugs (or legacy ids) → stored as ids; one naming nothing
        // in the project stays as written (and then fails validation below if the parser needs an id).
        UUID projectId = repos.projectIdOf(environmentId);
        JsonNode raw = RuntimeOptionsInput.mapModelRefs(
                repos.objectMapper.valueToTree(parsed.runtime()), ref -> {
                    UUID id = repos.resolveModelConfigRef(projectId, ref);
                    return id == null ? null : id.toString();
                });
        try {
            return AgentRuntimeOptions.canonicalize(raw);
        } catch (RuntimeOptionsException e) {
            log.warn("Agent {} has an invalid runtime block ({}); it will be ignored at runtime", parsed.filePath(), e.getMessage());
            return raw;
        }
    }

    /**
     * agent.yaml {@code model:} — a model config slug of the environment's project, or a legacy id.
     * A blank ref or one that names nothing leaves {@code modelConfigId} unset rather than failing.
     */
    private UUID modelConfigId(UUID environmentId, ParsedAgent parsed) {
        String ref = parsed.modelConfigRef();
        if (ref == null || ref.isBlank()) {
            return null;
        }
        UUID id = repos.resolveModelConfigRef(repos.projectIdOf(environmentId), ref);
        if (id == null) {
            log.warn("Agent YAML 'model' field '{}' names no model config of this project — leaving modelConfigId unset", ref);
        }
        return id;
    }

    @Override
    public List<String> versionLines(UUID environmentId) {
        return repos.agents.findByEnvironmentId(environmentId).stream()
                .map(a -> versionLine("agent", a.getId(), a.getSourceBlobSha(), a.getUpdatedAt())).toList();
    }

    @Override
    public Map<String, UUID> idsByPath(UUID environmentId) {
        Map<String, UUID> out = new HashMap<>();
        repos.agents.findByEnvironmentId(environmentId).forEach(e -> out.put(e.getFilePath(), e.getId()));
        return out;
    }
}
