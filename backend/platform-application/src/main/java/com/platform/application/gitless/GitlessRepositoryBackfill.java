package com.platform.application.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.config.GitlessProperties;
import com.platform.application.definition.DefinitionType;
import com.platform.application.definition.DefinitionTypeRegistry;
import com.platform.application.definition.SingletonDefinitionType;
import com.platform.application.definition.SkillDefinitionType;
import com.platform.application.gitless.legacy.LegacySnapshotContent;
import com.platform.application.gitless.legacy.LegacySnapshotRelations;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.gitwrite.GitRefs;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentMergeBaseEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentDocumentRepository;
import com.platform.persistence.jpa.repository.EnvironmentMergeBaseRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.SkillRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.serialize.YamlEntitySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The V13_2 data migration to the gitless virtual repository (docs/gitless.md), run once per
 * environment at application start (idempotent; off with {@code platform.gitless.backfill-on-startup=false}):
 * <ol>
 *   <li>every gitless environment without documents gets its files rendered from its current rows —
 *       exactly what a UI save of each definition writes — and is re-indexed from them, so each row
 *       is anchored to its file's blob sha (the version token from now on);</li>
 *   <li>every {@code environment_fork_snapshots} row (the former per-entity merge base) becomes an
 *       {@code environment_merge_bases} document for its definition's path, and is deleted. The base
 *       document is the side whose current content still equals the old snapshot (checked with the
 *       frozen former content model, {@link LegacySnapshotContent}); when both sides changed since,
 *       the parent's document is used (that definition's parent-side changes then count as already
 *       shared).</li>
 * </ol>
 */
@Component
public class GitlessRepositoryBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GitlessRepositoryBackfill.class);

    private final ProjectRepository projects;
    private final EnvironmentRepository environments;
    private final EnvironmentDocumentRepository documents;
    private final EnvironmentMergeBaseRepository mergeBases;
    private final GitlessRepositoryService repositories;
    private final GitChangeProposalService changes;
    private final DefinitionTypeRegistry definitionTypes;
    private final YamlEntitySerializer serializer;
    private final SkillRepository skills;
    private final AgentRepository agents;
    private final ToolRepository tools;
    private final KnowledgeBaseRepository knowledgeBases;
    private final FunctionRepository functions;
    private final LegacySnapshotRelations legacyRelations;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper objectMapper;
    private final boolean enabled;

    public GitlessRepositoryBackfill(ProjectRepository projects, EnvironmentRepository environments,
                                     EnvironmentDocumentRepository documents, EnvironmentMergeBaseRepository mergeBases,
                                     GitlessRepositoryService repositories, GitChangeProposalService changes,
                                     DefinitionTypeRegistry definitionTypes, YamlEntitySerializer serializer, SkillRepository skills,
                                     AgentRepository agents, ToolRepository tools, KnowledgeBaseRepository knowledgeBases,
                                     FunctionRepository functions, LegacySnapshotRelations.Repositories legacyRelations,
                                     JdbcTemplate jdbc, TransactionTemplate transactions, ObjectMapper objectMapper,
                                     GitlessProperties properties) {
        this.projects = projects;
        this.environments = environments;
        this.documents = documents;
        this.mergeBases = mergeBases;
        this.repositories = repositories;
        this.changes = changes;
        this.definitionTypes = definitionTypes;
        this.serializer = serializer;
        this.skills = skills;
        this.agents = agents;
        this.tools = tools;
        this.knowledgeBases = knowledgeBases;
        this.functions = functions;
        this.legacyRelations = legacyRelations;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.objectMapper = objectMapper;
        this.enabled = properties.backfillOnStartup();
    }

    @Override
    public void run(ApplicationArguments args) {
        if (enabled) {
            backfill();
        }
    }

    /** Runs both steps for every gitless project; per-environment failures are logged, never fatal. */
    public void backfill() {
        for (ProjectEntity project : projects.findAll()) {
            if (!GitRefs.gitless(project)) {
                continue;
            }
            for (EnvironmentEntity environment : parentsFirst(environments.findByProjectId(project.getId()))) {
                if (documents.existsByEnvironmentId(environment.getId())) {
                    continue;
                }
                try {
                    transactions.executeWithoutResult(status -> initialize(environment.getId()));
                } catch (RuntimeException e) {
                    log.warn("Could not initialise the virtual repository of gitless environment {}: {}",
                            environment.getId(), e.getMessage(), e);
                }
            }
        }
        try {
            transactions.executeWithoutResult(status -> migrateForkSnapshots());
        } catch (RuntimeException e) {
            log.warn("Could not convert the gitless fork snapshots into merge bases: {}", e.getMessage(), e);
        }
    }

    /** Renders and stores the environment's files from its rows, then indexes them. */
    void initialize(UUID environmentId) {
        Map<String, String> files = new LinkedHashMap<>(changes.renderDefinitionFiles(environmentId));
        if (definitionTypes.forKey("skill").orElse(null) instanceof SkillDefinitionType skillType) {
            skills.findByEnvironmentIdOrderBySlugAsc(environmentId).forEach(skill ->
                    files.putAll(serializer.toFiles(skillType.toParsed(skill, skill.getId().toString()))));
        }
        for (DefinitionType type : definitionTypes.all()) {
            if (type instanceof SingletonDefinitionType singleton) {
                singleton.current(environmentId).ifPresent(parsed -> files.put(singleton.kind().path(), serializer.toYaml(parsed)));
            }
        }
        if (files.isEmpty()) {
            return;
        }
        files.forEach((path, content) -> repositories.repository().put(environmentId, path, content));
        List<String> errors = repositories.indexAll(environmentId);
        log.info("Initialised the virtual repository of gitless environment {} with {} files{}", environmentId, files.size(),
                errors.isEmpty() ? "" : " (errors: " + errors + ")");
    }

    /** Converts every {@code environment_fork_snapshots} row into a merge-base document. */
    void migrateForkSnapshots() {
        // The legacy table stays until a later release drops it; once it is gone there is nothing to convert.
        if (jdbc.queryForObject("SELECT to_regclass('environment_fork_snapshots') IS NOT NULL", Boolean.class) != Boolean.TRUE) {
            return;
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, environment_id, source_environment_id, entity_type, "
                + "entity_id, source_entity_id, content_hash FROM environment_fork_snapshots");
        if (rows.isEmpty()) {
            return;
        }
        Map<UUID, Map<String, DefinitionDocuments.Definition>> definitionsByEnvironment = new HashMap<>();
        Instant now = Instant.now();
        int converted = 0;
        for (Map<String, Object> row : rows) {
            UUID child = (UUID) row.get("environment_id");
            UUID parent = (UUID) row.get("source_environment_id");
            String entityType = (String) row.get("entity_type");
            UUID childId = (UUID) row.get("entity_id");
            UUID parentId = (UUID) row.get("source_entity_id");
            String baseHash = (String) row.get("content_hash");
            Optional<DefinitionType> type = definitionTypes.all().stream().filter(t -> t.snapshotType().equals(entityType)).findFirst();
            Optional<String> parentPath = type.flatMap(t -> t.filePathOf(parentId));
            Optional<String> childPath = type.flatMap(t -> t.filePathOf(childId));
            String path = parentPath.or(() -> childPath).orElse(null);
            if (path != null) {
                DefinitionDocuments.Definition childDoc = definitionsByEnvironment
                        .computeIfAbsent(child, repositories::definitions).get(childPath.orElse(path));
                DefinitionDocuments.Definition parentDoc = definitionsByEnvironment
                        .computeIfAbsent(parent, repositories::definitions).get(parentPath.orElse(path));
                DefinitionDocuments.Definition base;
                if (childDoc != null && Objects.equals(baseHash, legacyHash(entityType, childId))) {
                    base = childDoc;
                } else if (parentDoc != null && Objects.equals(baseHash, legacyHash(entityType, parentId))) {
                    base = parentDoc;
                } else {
                    base = parentDoc != null ? parentDoc : childDoc;
                }
                if (base != null) {
                    JsonNode content = base.document();
                    mergeBases.save(EnvironmentMergeBaseEntity.builder().childEnvironmentId(child).parentEnvironmentId(parent)
                            .path(path).content(content).updatedAt(now).build());
                    converted++;
                }
            }
            jdbc.update("DELETE FROM environment_fork_snapshots WHERE id = ?", row.get("id"));
        }
        log.info("Converted {} of {} gitless fork snapshots into merge bases", converted, rows.size());
    }

    /** The former engine's content hash of one row (null for types it can no longer reproduce). */
    private String legacyHash(String entityType, UUID entityId) {
        Map<String, Object> content = switch (entityType) {
            case "AGENT" -> agents.findById(entityId)
                    .map(a -> LegacySnapshotContent.agentContent(a, legacyRelations)).orElse(null);
            case "TOOL" -> tools.findById(entityId).map(LegacySnapshotContent::toolContent).orElse(null);
            case "KNOWLEDGE_BASE" -> knowledgeBases.findById(entityId)
                    .map(kb -> LegacySnapshotContent.knowledgeBaseContent(kb, legacyRelations)).orElse(null);
            case "FUNCTION" -> functions.findById(entityId).map(LegacySnapshotContent::functionContent).orElse(null);
            default -> null;
        };
        return content == null ? null : LegacySnapshotContent.contentHash(objectMapper, content);
    }

    /** Fork parents before their children, so a child's base can name its parent's documents. */
    static List<EnvironmentEntity> parentsFirst(List<EnvironmentEntity> environments) {
        Map<UUID, EnvironmentEntity> byId = new HashMap<>();
        environments.forEach(e -> byId.put(e.getId(), e));
        List<EnvironmentEntity> out = new ArrayList<>(environments);
        out.sort(Comparator.comparingInt(e -> depth(e, byId)));
        return out;
    }

    private static int depth(EnvironmentEntity environment, Map<UUID, EnvironmentEntity> byId) {
        int depth = 0;
        EnvironmentEntity current = environment;
        while (current != null && current.getForkedFromEnvironmentId() != null && depth < 64) {
            current = byId.get(current.getForkedFromEnvironmentId());
            depth++;
        }
        return depth;
    }
}
