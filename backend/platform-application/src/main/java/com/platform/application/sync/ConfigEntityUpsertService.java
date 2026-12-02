package com.platform.application.sync;

import com.platform.application.definition.AgentDefinitionType;
import com.platform.application.definition.DefinitionType;
import com.platform.application.definition.DefinitionTypeRegistry;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.sync.ParsedAgent;
import com.platform.sync.ParsedEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * "Given a {@link ParsedEntity}, upsert the matching Postgres row" for both git-sync entry points
 * ({@link GitSyncEventHandler}, incremental per push, and {@code EnvironmentResyncService}, full
 * branch tree). Every per-type operation is the type's {@link DefinitionType} in the
 * {@link DefinitionTypeRegistry} (audit #10) — this class only orders and dispatches.
 */
@Service
public class ConfigEntityUpsertService {

    private static final Logger log = LoggerFactory.getLogger(ConfigEntityUpsertService.class);

    private final DefinitionTypeRegistry definitionTypes;
    private final AgentRepository agentRepository;

    public ConfigEntityUpsertService(DefinitionTypeRegistry definitionTypes, AgentRepository agentRepository) {
        this.definitionTypes = definitionTypes;
        this.agentRepository = agentRepository;
    }

    /**
     * Upserts a batch of parsed files from one revision in dependency order (the registry's:
     * referenced types first, agents last) and then reconciles every agent's relations once more,
     * so an edge to an agent whose file comes later (or a grant of a tool in the same push) still
     * resolves. Per-entity failures are collected, never thrown.
     *
     * @return {@code "<path>: <message>"} for each entity that failed
     */
    public List<String> upsertAll(UUID environmentId, List<ParsedEntity> parsed, String commitSha) {
        List<String> errors = new ArrayList<>();
        List<DefinitionType> order = definitionTypes.all();
        List<ParsedEntity> ordered = new ArrayList<>(parsed);
        ordered.sort(Comparator.comparingInt(p -> order.indexOf(definitionTypes.forParsed(p))));
        List<ParsedAgent> agents = new ArrayList<>();
        for (ParsedEntity entity : ordered) {
            try {
                upsert(environmentId, entity, commitSha);
                if (entity instanceof ParsedAgent agent) {
                    agents.add(agent);
                }
            } catch (RuntimeException e) {
                errors.add(entity.filePath() + ": " + e.getMessage());
                log.warn("Failed to upsert {} in environment {}: {}", entity.filePath(), environmentId, e.getMessage(), e);
            }
        }
        if (agents.size() > 1 && definitionTypes.forKey("agent").orElse(null) instanceof AgentDefinitionType agentType) {
            for (ParsedAgent agent : agents) {
                try {
                    agentRepository.findByEnvironmentIdAndSlug(environmentId, agent.slug())
                            .ifPresent(entity -> agentType.reconcileRelations(entity, agent, false));
                } catch (RuntimeException e) {
                    errors.add(agent.filePath() + " (relations): " + e.getMessage());
                }
            }
        }
        return errors;
    }

    /** Upserts one parsed file through its definition type. */
    public void upsert(UUID environmentId, ParsedEntity parsed, String commitSha) {
        definitionTypes.forParsed(parsed).upsert(environmentId, parsed, commitSha);
    }

    /** Every stored definition file path in the environment, across all types. */
    public Set<String> currentFilePaths(UUID environmentId) {
        Set<String> paths = new HashSet<>();
        definitionTypes.all().forEach(type -> paths.addAll(type.filePaths(environmentId)));
        return paths;
    }

    /**
     * Deletes whichever entity is stored at {@code filePath} (a file confirmed gone from the branch);
     * dependent rows cascade at the database level. Returns whether a row was deleted.
     */
    public boolean deleteIfExists(UUID environmentId, String filePath) {
        // Only the primary file's removal removes the entity; a removed companion file (a skill's
        // reference) is a change of the entity, re-synced from its primary file.
        return definitionTypes.forPath(filePath)
                .filter(type -> type.kind().primaryPath(filePath).equals(filePath))
                .map(type -> type.deleteByFilePath(environmentId, filePath))
                .orElseGet(() -> {
                    log.warn("deleteIfExists called with a path matching no definition type: {}", filePath);
                    return false;
                });
    }
}
