package com.platform.application.gitless;

import com.platform.application.sync.ConfigEntityUpsertService;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentMergeBaseEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentMergeBaseRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.sync.ConfigFileParser;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A gitless environment's virtual repository as a whole: its definitions, the Postgres index synced
 * from them (exactly like a git branch sync: {@link ConfigEntityUpsertService}), and fork — copy
 * every file, record the merge bases, index the copy (docs/gitless.md).
 */
@Service
public class GitlessRepositoryService {

    private static final Logger log = LoggerFactory.getLogger(GitlessRepositoryService.class);
    private static final String MAIN_AGENT_SLUG = "oracle";

    private final GitlessRepositoryAdapter repository;
    private final DefinitionDocuments documents;
    private final ConfigFileParser parser;
    private final ConfigEntityUpsertService upserts;
    private final EnvironmentRepository environments;
    private final AgentRepository agents;
    private final EnvironmentMergeBaseRepository mergeBases;

    public GitlessRepositoryService(GitlessRepositoryAdapter repository, DefinitionDocuments documents, ConfigFileParser parser,
                                    ConfigEntityUpsertService upserts, EnvironmentRepository environments, AgentRepository agents,
                                    EnvironmentMergeBaseRepository mergeBases) {
        this.repository = repository;
        this.documents = documents;
        this.parser = parser;
        this.upserts = upserts;
        this.environments = environments;
        this.agents = agents;
        this.mergeBases = mergeBases;
    }

    public GitlessRepositoryAdapter repository() {
        return repository;
    }

    public Map<String, String> files(UUID environmentId) {
        return repository.files(environmentId);
    }

    public Map<String, DefinitionDocuments.Definition> definitions(UUID environmentId) {
        return documents.definitions(files(environmentId));
    }

    /**
     * Syncs the index rows of the given definitions (primary paths) from the environment's files: a
     * present file is parsed and upserted (dependency-ordered, relations reconciled), a missing one
     * deletes its row. The same path a git push takes.
     *
     * @return per-file errors ({@code "<path>: <message>"})
     */
    @Transactional
    public List<String> index(UUID environmentId, Collection<String> primaryPaths) {
        Map<String, String> files = files(environmentId);
        String head = repository.head(environmentId);
        List<ParsedEntity> parsed = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (String path : new LinkedHashSet<>(primaryPaths)) {
            DefinitionKind kind = DefinitionKinds.forPath(path).orElse(null);
            if (kind == null) {
                continue;
            }
            if (!files.containsKey(path)) {
                upserts.deleteIfExists(environmentId, path);
                continue;
            }
            try {
                parsed.add(parser.parse(path, files.get(path), DefinitionDocuments.companions(kind, path, files)));
            } catch (RuntimeException e) {
                errors.add(path + ": " + e.getMessage());
                log.warn("Gitless environment {}: {} does not parse: {}", environmentId, path, e.getMessage());
            }
        }
        errors.addAll(upserts.upsertAll(environmentId, parsed, head));
        adoptMainAgent(environmentId);
        return errors;
    }

    /** Re-indexes every definition of the environment and removes rows whose file is gone. */
    @Transactional
    public List<String> indexAll(UUID environmentId) {
        Map<String, String> files = files(environmentId);
        Set<String> paths = new HashSet<>();
        files.keySet().stream().filter(DefinitionKinds::isPrimaryPath).forEach(paths::add);
        Set<String> stale = new HashSet<>(upserts.currentFilePaths(environmentId));
        stale.removeAll(files.keySet());
        paths.addAll(stale);
        return index(environmentId, paths);
    }

    /**
     * Gitless fork: every file of {@code sourceEnvironmentId} is copied into the (already created)
     * {@code targetEnvironmentId}, each definition's canonical document becomes the pair's merge base,
     * and the copy is indexed. Environment settings (variable values, webhooks) are copied separately.
     */
    @Transactional
    public void fork(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        repository.copy(sourceEnvironmentId, targetEnvironmentId);
        Instant now = Instant.now();
        definitions(sourceEnvironmentId).forEach((path, definition) -> mergeBases.save(EnvironmentMergeBaseEntity.builder()
                .childEnvironmentId(targetEnvironmentId)
                .parentEnvironmentId(sourceEnvironmentId)
                .path(path)
                .content(definition.document())
                .updatedAt(now)
                .build()));
        indexAll(targetEnvironmentId);
    }

    /** An environment without a main agent adopts its {@code oracle} agent (as a git resync does). */
    private void adoptMainAgent(UUID environmentId) {
        EnvironmentEntity environment = environments.findById(environmentId).orElse(null);
        if (environment == null || environment.getMainAgentId() != null) {
            return;
        }
        agents.findByEnvironmentIdAndSlug(environmentId, MAIN_AGENT_SLUG).ifPresent(oracle -> {
            environment.setMainAgentId(oracle.getId());
            environments.save(environment);
        });
    }
}
