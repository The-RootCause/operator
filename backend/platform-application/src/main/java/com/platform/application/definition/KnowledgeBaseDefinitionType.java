package com.platform.application.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.knowledge.RetrievalSettingsResolver;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.RerankerConnectionEntity;
import com.platform.persistence.jpa.entity.VectorDatabaseConnectionEntity;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedKnowledgeBase;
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

/** Knowledge bases ({@code knowledge/<slug>/kb.yaml}) and their sources. */
@Component
public class KnowledgeBaseDefinitionType extends AbstractDefinitionType {

    public KnowledgeBaseDefinitionType(DefinitionRepositories repos) {
        super(DefinitionKinds.KNOWLEDGE_BASE, repos);
    }

    @Override
    public Set<String> filePaths(UUID environmentId) {
        return repos.knowledgeBases.findByEnvironmentId(environmentId).stream().map(KnowledgeBaseEntity::getFilePath).collect(Collectors.toSet());
    }

    @Override
    public boolean deleteByFilePath(UUID environmentId, String filePath) {
        return repos.knowledgeBases.findByEnvironmentIdAndFilePath(environmentId, filePath)
                .map(entity -> { repos.knowledgeBases.delete(entity); return true; }).orElse(false);
    }

    @Override
    public Optional<String> filePathOf(UUID entityId) {
        return repos.knowledgeBases.findById(entityId).map(KnowledgeBaseEntity::getFilePath);
    }

    @Override
    public void upsert(UUID environmentId, ParsedEntity parsedEntity, String commitSha) {
        ParsedKnowledgeBase parsed = (ParsedKnowledgeBase) parsedEntity;
        KnowledgeBaseEntity entity = repos.knowledgeBases.findByEnvironmentIdAndSlug(environmentId, parsed.slug())
                .orElseGet(() -> KnowledgeBaseEntity.builder().environmentId(environmentId).slug(parsed.slug()).build());
        entity.setFilePath(parsed.filePath());
        entity.setChunkingConfig(repos.objectMapper.valueToTree(parsed.chunkingConfig()));
        applyEmbeddingModel(environmentId, entity, parsed);
        applyIntegrations(environmentId, entity, parsed);
        markSynced(entity.getPendingPrUrl(), entity.getSourceBlobSha(), commitSha, parsed.blobSha(),
                entity::setSourceCommitSha, entity::setSourceBlobSha, entity::setSyncStatus, entity::setPendingPrUrl);
        entity.setUpdatedAt(Instant.now());
        KnowledgeBaseEntity saved = repos.knowledgeBases.save(entity);
        KnowledgeBaseEntity kb = saved == null ? entity : saved;
        if (parsed.sources() != null && repos.kbSourceReconciler() != null && kb.getId() != null) {
            List<String> skipped = repos.kbSourceReconciler().reconcile(kb, parsed.sources());
            if (!skipped.isEmpty()) {
                log.info("kb.yaml {} lists sources that were skipped: {}", parsed.filePath(), skipped);
            }
            repos.knowledgeBases.save(kb);
        }
    }

    /**
     * kb.yaml {@code embedding_model:} → {@code embeddingModelConfigId} (a model config of the
     * environment's project). A changed model on an existing KB marks it {@code needsReindex} (the
     * vectors were embedded by the old one). An unresolvable reference keeps the current value and
     * is logged — a sync never silently drops retrieval.
     */
    void applyEmbeddingModel(UUID environmentId, KnowledgeBaseEntity entity, ParsedKnowledgeBase parsed) {
        String ref = parsed.embeddingModelConfigRef();
        UUID previous = entity.getEmbeddingModelConfigId();
        UUID next;
        if (ref == null || ref.isBlank()) {
            next = null;
        } else {
            next = repos.resolveModelConfigRef(repos.projectIdOf(environmentId), ref);
            if (next == null) {
                log.warn("kb.yaml {} references unknown embedding model '{}' — keeping the current one", parsed.filePath(), ref);
                return;
            }
        }
        entity.setEmbeddingModelConfigId(next);
        if (entity.getId() != null && !Objects.equals(previous, next)) {
            entity.setNeedsReindex(true);
        }
    }

    /**
     * kb.yaml {@code vector_database: <slug>} / {@code retrieval: {..., reranker: <slug>,
     * llm_rerank_model: <slug>}} → ids in the environment's project. An unknown slug (e.g. a branch
     * written on another instance) is logged and treated as "not set" — vector_database falls back to
     * the built-in store, the safe/visible failure (the KB then reports needsReindex).
     */
    void applyIntegrations(UUID environmentId, KnowledgeBaseEntity entity, ParsedKnowledgeBase parsed) {
        UUID projectId = repos.projectIdOf(environmentId);
        UUID previousStore = entity.getVectorDatabaseId();
        UUID vectorDatabaseId = null;
        String storeSlug = parsed.vectorDatabaseRef();
        if (storeSlug != null && !storeSlug.isBlank() && !"builtin".equals(storeSlug) && projectId != null) {
            vectorDatabaseId = repos.vectorDatabases.findByProjectIdAndSlug(projectId, storeSlug)
                    .map(VectorDatabaseConnectionEntity::getId).orElse(null);
            if (vectorDatabaseId == null) {
                log.warn("kb.yaml {} references unknown vector database '{}' in project {} — using the built-in store",
                        parsed.filePath(), storeSlug, projectId);
            }
        }
        entity.setVectorDatabaseId(vectorDatabaseId);
        if (entity.getId() != null && !Objects.equals(previousStore, vectorDatabaseId)) {
            entity.setNeedsReindex(true);
        }
        entity.setRetrievalConfig(RetrievalSettingsResolver.fromYaml(
                parsed.retrievalConfig(),
                slug -> projectId == null ? null : repos.rerankers.findByProjectIdAndSlug(projectId, slug)
                        .map(RerankerConnectionEntity::getId).orElse(null),
                ref -> repos.resolveModelConfigRef(projectId, ref),
                slug -> log.warn("kb.yaml {} references unknown reranker or model '{}' in project {} — not applied",
                        parsed.filePath(), slug, projectId)));
    }

    @Override
    public List<String> versionLines(UUID environmentId) {
        return repos.knowledgeBases.findByEnvironmentId(environmentId).stream()
                .map(kb -> versionLine("kb", kb.getId(), kb.getSourceBlobSha(), kb.getUpdatedAt())).toList();
    }

    @Override
    public Map<String, UUID> idsByPath(UUID environmentId) {
        Map<String, UUID> out = new HashMap<>();
        repos.knowledgeBases.findByEnvironmentId(environmentId).forEach(e -> out.put(e.getFilePath(), e.getId()));
        return out;
    }
}
