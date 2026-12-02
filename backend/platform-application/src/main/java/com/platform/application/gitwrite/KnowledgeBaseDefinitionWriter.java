package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.gitwrite.DefinitionWriteService.Target;
import com.platform.application.gitwrite.GitChangeProposalService.IntegrationChange;
import com.platform.application.gitwrite.GitChangeProposalService.KnowledgeBaseChangeInput;
import com.platform.application.gitwrite.GitChangeProposalService.NewEntityResult;
import com.platform.application.gitwrite.GitChangeProposalService.NewKnowledgeBaseInput;
import com.platform.application.knowledge.KbSourceReconciler;
import com.platform.application.knowledge.KnowledgeBaseQueryService;
import com.platform.application.knowledge.KnowledgeIngestionService;
import com.platform.application.knowledge.KnowledgeVectorCleanupService;
import com.platform.application.knowledge.RetrievalSettingsResolver;
import com.platform.application.modelconfig.ModelConfigQueryService;
import com.platform.application.modelconnection.ModelRoleDefaults;
import com.platform.domain.Provider;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import com.platform.persistence.jpa.repository.VectorDatabaseConnectionRepository;
import com.platform.sync.ParsedKbSource;
import com.platform.sync.ParsedKnowledgeBase;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.serialize.YamlEntitySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Knowledge bases ({@code knowledge/<slug>/kb.yaml}) through the shared write path
 * ({@link DefinitionWriteService}): create (one per environment), change (with the reindex a
 * model/chunking/store change needs), delete (with the KB's vectors), and the kb.yaml rendering
 * ({@link ParsedKnowledgeBase} via {@link YamlEntitySerializer}). Source-only edits are
 * {@link KnowledgeBaseSourcesWriter}.
 *
 * <p>Optional collaborators (absent in plain unit tests): {@link ModelRoleDefaults} (the project's
 * DEFAULT_EMBEDDING model for a KB created without one) and {@link KnowledgeVectorCleanupService}
 * (removes the vectors of a deleted KB).
 */
@Service
public class KnowledgeBaseDefinitionWriter {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseDefinitionWriter.class);

    /** Providers {@code EmbeddingModelFactoryImpl} actually supports — see that class's javadoc. */
    private static final Set<Provider> EMBEDDING_CAPABLE_PROVIDERS =
            Set.of(Provider.OPENAI, Provider.OLLAMA, Provider.OPENAI_COMPATIBLE);

    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KbSourceRepository kbSourceRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final EnvironmentRepository environmentRepository;
    private final VectorDatabaseConnectionRepository vectorDatabaseConnectionRepository;
    private final RerankerConnectionRepository rerankerConnectionRepository;
    private final KnowledgeIngestionService knowledgeIngestionService;
    private final YamlEntitySerializer yamlEntitySerializer;
    private final ObjectMapper objectMapper;
    private final DefinitionWriteService writes;
    private final DefinitionModelRefs modelRefs;
    private final ObjectProvider<ModelRoleDefaults> modelRoleDefaults;
    private final ObjectProvider<KnowledgeVectorCleanupService> vectorCleanup;

    KnowledgeBaseDefinitionWriter(KnowledgeBaseRepository knowledgeBaseRepository, KbSourceRepository kbSourceRepository,
                                  ModelConfigRepository modelConfigRepository, EnvironmentRepository environmentRepository,
                                  VectorDatabaseConnectionRepository vectorDatabaseConnectionRepository,
                                  RerankerConnectionRepository rerankerConnectionRepository,
                                  KnowledgeIngestionService knowledgeIngestionService, YamlEntitySerializer yamlEntitySerializer,
                                  ObjectMapper objectMapper, DefinitionWriteService writes, DefinitionModelRefs modelRefs,
                                  ObjectProvider<ModelRoleDefaults> modelRoleDefaults,
                                  ObjectProvider<KnowledgeVectorCleanupService> vectorCleanup) {
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.kbSourceRepository = kbSourceRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.environmentRepository = environmentRepository;
        this.vectorDatabaseConnectionRepository = vectorDatabaseConnectionRepository;
        this.rerankerConnectionRepository = rerankerConnectionRepository;
        this.knowledgeIngestionService = knowledgeIngestionService;
        this.yamlEntitySerializer = yamlEntitySerializer;
        this.objectMapper = objectMapper;
        this.writes = writes;
        this.modelRefs = modelRefs;
        this.modelRoleDefaults = modelRoleDefaults;
        this.vectorCleanup = vectorCleanup;
    }

    /**
     * Same create flow as {@link AgentDefinitionWriter#proposeNewAgent}, writing
     * {@code knowledge/<slug>/kb.yaml} from the canonical {@link ParsedKnowledgeBase} mapping (the
     * {@code embedding_model}/{@code chunking}/{@code sources}-keyed shape {@code YamlConfigFileParser}
     * parses back).
     *
     * <p>When {@code input.embeddingModelConfigRef()} is null/blank, a default is chosen
     * ({@link #defaultEmbeddingModelConfigId}) rather than leaving retrieval disabled; an explicit
     * ref is always respected as is.
     *
     * <p><b>One knowledge base per environment</b>: throws {@link IllegalArgumentException} (400),
     * naming the existing KB, if the environment already has one. This is the only way a knowledge
     * base comes into existence: reads ({@code KnowledgeBaseQueryService.findForEnvironment}) never
     * create one.
     */
    public NewEntityResult proposeNewKnowledgeBase(UUID environmentId, NewKnowledgeBaseInput input, String actorPrincipalId) {
        Target target = writes.target(environmentId);
        ProjectEntity project = target.project();

        List<KnowledgeBaseEntity> existingKbs = knowledgeBaseRepository.findByEnvironmentId(environmentId);
        if (!existingKbs.isEmpty()) {
            KnowledgeBaseEntity existing = KnowledgeBaseQueryService.oldest(existingKbs);
            throw new IllegalArgumentException("Environment already has a knowledge base ('" + existing.getSlug()
                    + "', id=" + existing.getId() + ") — only one knowledge base is allowed per environment. "
                    + "Fetch it via GET /api/v1/environments/{envId}/knowledge-base instead of creating a new one.");
        }

        String slug = DefinitionWriteService.slugify(input.name());
        if (knowledgeBaseRepository.findByEnvironmentIdAndSlug(environmentId, slug).isPresent()) {
            throw new IllegalArgumentException("A knowledge base named '" + input.name() + "' already exists in this environment");
        }
        String filePath = DefinitionKinds.KNOWLEDGE_BASE.filePath(slug);
        UUID embeddingModelConfigId;
        if (input.embeddingModelConfigRef() != null && !input.embeddingModelConfigRef().isBlank()) {
            embeddingModelConfigId = modelRefs.id(project.getId(), input.embeddingModelConfigRef(), "embeddingModelConfigRef");
        } else {
            embeddingModelConfigId = defaultEmbeddingModelConfigId(environmentId);
            if (embeddingModelConfigId != null) {
                log.info("Knowledge base '{}' in environment {} created with no embeddingModelConfigId — "
                        + "defaulted to model config {}", slug, environmentId, embeddingModelConfigId);
            }
        }
        String embeddingModelConfigRefForYaml = modelRefs.yamlRef(embeddingModelConfigId);

        KnowledgeBaseEntity saved = knowledgeBaseRepository.save(KnowledgeBaseEntity.builder()
                .environmentId(environmentId)
                .slug(slug)
                .filePath(filePath)
                .embeddingModelConfigId(embeddingModelConfigId)
                .chunkingConfig(input.chunkingConfig() == null ? null : objectMapper.valueToTree(input.chunkingConfig()))
                .syncStatus(SyncStatus.DIRTY)
                .updatedAt(Instant.now())
                .build());

        String yamlContent = yamlEntitySerializer.toYaml(
                toParsedKnowledgeBase(saved, filePath, embeddingModelConfigRefForYaml, input.chunkingConfig(), null, null));

        // A direct commit anchors the row CLEAN: a DIRTY one would hide a freshly created KB from the
        // environment-wide test-query endpoint, which only serves CLEAN ("published") knowledge bases.
        ChangeProposalResult result = writes.create(target, DefinitionRow.of(saved, knowledgeBaseRepository), filePath,
                yamlContent, "Create knowledge base " + slug + " via platform UI", actorPrincipalId, "knowledgeBase",
                saved.getId());
        return new NewEntityResult(saved.getId(), result);
    }

    /**
     * Changes a KB's embedding model, chunking, vector database or retrieval settings. When the
     * embedding model, chunking or vector database actually changed and the change landed as a direct
     * commit, a reindex ({@link KnowledgeIngestionService#reindex}) runs synchronously right after —
     * best effort: a failure is logged, never thrown, so a successful config change is never reported
     * as failed because e.g. the embedding provider was unreachable. An embedding model change forces
     * a full pgvector table rebuild ({@code dropTableFirst}); a chunking-only change stays
     * incremental. A pull request changes nothing served and reindexes nothing.
     */
    public ChangeProposalResult proposeKnowledgeBaseChange(
            UUID environmentId, UUID kbId, KnowledgeBaseChangeInput input, String baseBlobSha, String actorPrincipalId) {
        KnowledgeBaseEntity kb = knowledgeBaseRepository.findById(kbId)
                .filter(k -> k.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new IllegalArgumentException("Knowledge base not found in environment: " + kbId));
        Target target = writes.target(environmentId);
        ProjectEntity project = target.project();

        UUID previousEmbeddingModelConfigId = kb.getEmbeddingModelConfigId();
        JsonNode previousChunkingConfig = kb.getChunkingConfig();
        UUID newEmbeddingModelConfigId = modelRefs.id(project.getId(), input.embeddingModelConfigRef(), "embeddingModelConfigRef");
        JsonNode newChunkingConfig = input.chunkingConfig() == null ? null : objectMapper.valueToTree(input.chunkingConfig());
        boolean embeddingModelChanged = !Objects.equals(previousEmbeddingModelConfigId, newEmbeddingModelConfigId);
        boolean chunkingConfigChanged = !Objects.equals(previousChunkingConfig, newChunkingConfig);
        IntegrationChange integrations = input.integrations() == null ? IntegrationChange.UNCHANGED : input.integrations();
        UUID newVectorDatabaseId = integrations.setVectorDatabase() ? integrations.vectorDatabaseId() : kb.getVectorDatabaseId();
        if (newVectorDatabaseId != null) {
            boolean sameProject = vectorDatabaseConnectionRepository.findById(newVectorDatabaseId)
                    .map(vs -> vs.getProjectId().equals(project.getId())).orElse(false);
            if (!sameProject) {
                throw new IllegalArgumentException("vectorDatabaseId does not reference a vector database in this project");
            }
        }
        JsonNode newRetrievalConfig = integrations.setRetrieval()
                ? RetrievalSettingsResolver.normalizeKbRetrieval(integrations.retrieval(),
                        id -> rerankerConnectionRepository.findById(id).map(r -> r.getProjectId().equals(project.getId())).orElse(false),
                        id -> modelConfigRepository.findById(id)
                                .filter(mc -> mc.getProjectId() == null || mc.getProjectId().equals(project.getId()))
                                .filter(ModelConfigQueryService::isChatCapable)
                                .isPresent())
                : kb.getRetrievalConfig();
        boolean vectorDatabaseChanged = !Objects.equals(kb.getVectorDatabaseId(), newVectorDatabaseId);

        String yamlContent = yamlEntitySerializer.toYaml(
                toParsedKnowledgeBase(kb, kb.getFilePath(), modelRefs.yamlRef(newEmbeddingModelConfigId), input.chunkingConfig(),
                        newVectorDatabaseId, newRetrievalConfig));

        JsonNode before = objectMapper.valueToTree(Map.of(
                "embeddingModelConfigId", String.valueOf(kb.getEmbeddingModelConfigId()),
                "chunkingConfig", kb.getChunkingConfig() == null ? Map.of() : kb.getChunkingConfig()));

        ChangeProposalResult result = writes.write(target, kb.getFilePath(), yamlContent, baseBlobSha,
                "Update knowledge base " + kb.getSlug() + " via platform UI", actorPrincipalId, "knowledgeBase", kb.getId(), before);

        // Audit #5: a pull request keeps the served config; the content lands when the merge is synced.
        writes.settleChange(DefinitionRow.of(kb, knowledgeBaseRepository), result, () -> {
            kb.setEmbeddingModelConfigId(newEmbeddingModelConfigId);
            kb.setChunkingConfig(newChunkingConfig);
            applyIntegrationFields(kb, newVectorDatabaseId, newRetrievalConfig, vectorDatabaseChanged);
        });

        if (result instanceof ChangeProposalResult.DirectCommit && (embeddingModelChanged || chunkingConfigChanged || vectorDatabaseChanged)) {
            try {
                knowledgeIngestionService.reindex(kb.getId(), actorPrincipalId, embeddingModelChanged);
            } catch (RuntimeException e) {
                log.warn("Reindex triggered by knowledge base {} config change failed: {}", kb.getId(), e.getMessage(), e);
            }
        }

        return result;
    }

    /**
     * Deletes a knowledge base through the same change path as a tool: its {@code kb.yaml} is removed
     * from the branch (git host or gitless virtual repository; compare-and-swap on the KB's anchored
     * blob sha), then — on a direct commit — the row (cascading to {@code kb_sources}/
     * {@code kb_documents}/{@code agent_knowledge_base_links}) and its vectors. A pull request leaves
     * the KB serving, marked pending, until the deletion merges (the sync removes the row); a stale
     * base changes nothing (and, gitless, is not a sync conflict).
     */
    public ChangeProposalResult deleteKnowledgeBase(UUID environmentId, UUID kbId, String actorPrincipalId) {
        KnowledgeBaseEntity kb = knowledgeBaseRepository.findById(kbId)
                .filter(k -> k.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new IllegalArgumentException("Knowledge base not found in environment: " + kbId));
        Target target = writes.target(environmentId);

        List<KbSourceEntity> sources = kbSourceRepository.findByKnowledgeBaseId(kbId);
        JsonNode before = objectMapper.valueToTree(Map.of("slug", kb.getSlug(), "sourceCount", sources.size()));

        DefinitionRow row = DefinitionRow.of(kb, knowledgeBaseRepository).withDelete(() -> {
            knowledgeBaseRepository.deleteById(kbId);
            KnowledgeVectorCleanupService cleanup = vectorCleanup.getIfAvailable();
            if (cleanup != null) {
                cleanup.knowledgeBaseDeleted(kb);
            }
        });
        return writes.delete(target, row, kb.getFilePath(), kb.getSourceBlobSha(),
                "Delete knowledge base " + kb.getSlug() + " via platform UI", actorPrincipalId, "knowledgeBase", kbId, before);
    }

    /** kb.yaml of every knowledge base of the environment, exactly as a UI save writes it (path → content). */
    Map<String, String> renderFiles(UUID environmentId) {
        Map<String, String> files = new LinkedHashMap<>();
        for (KnowledgeBaseEntity kb : knowledgeBaseRepository.findByEnvironmentId(environmentId)) {
            files.put(kb.getFilePath(), kbYaml(kb, currentSources(kb)));
        }
        return files;
    }

    /** kb.yaml of the stored knowledge base with the given {@code sources:}. */
    String kbYaml(KnowledgeBaseEntity kb, List<ParsedKbSource> sources) {
        @SuppressWarnings("unchecked")
        Map<String, Object> chunking = kb.getChunkingConfig() == null || !kb.getChunkingConfig().isObject()
                ? null : objectMapper.convertValue(kb.getChunkingConfig(), Map.class);
        return yamlEntitySerializer.toYaml(toParsedKnowledgeBase(kb, kb.getFilePath(),
                modelRefs.yamlRef(kb.getEmbeddingModelConfigId()), chunking, kb.getVectorDatabaseId(), kb.getRetrievalConfig(),
                sources));
    }

    /** The KB's stored sources ({@code kb_sources}) in kb.yaml form. */
    List<ParsedKbSource> currentSources(KnowledgeBaseEntity kb) {
        return kb.getId() == null ? List.of()
                : kbSourceRepository.findByKnowledgeBaseId(kb.getId()).stream()
                        .map(KbSourceReconciler::toParsed)
                        .toList();
    }

    /**
     * The first model config of the environment's project whose provider
     * {@code EmbeddingModelFactoryImpl} supports, or {@code null} — the project's DEFAULT_EMBEDDING
     * model wins when one is set. Deliberately "first found": there is no other signal to rank by.
     */
    private UUID defaultEmbeddingModelConfigId(UUID environmentId) {
        UUID projectId = environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .orElse(null);
        ModelRoleDefaults defaults = modelRoleDefaults.getIfAvailable();
        if (defaults != null) {
            UUID byRole = defaults.defaultEmbeddingModelConfigId(projectId).orElse(null);
            if (byRole != null) {
                return byRole;
            }
        }
        return modelConfigRepository.findByProjectId(projectId).stream()
                .filter(mc -> EMBEDDING_CAPABLE_PROVIDERS.contains(mc.getProvider()))
                .map(ModelConfigEntity::getId)
                .findFirst()
                .orElse(null);
    }

    private ParsedKnowledgeBase toParsedKnowledgeBase(
            KnowledgeBaseEntity kb, String filePath, String embeddingModelConfigRef, Map<String, Object> chunkingConfig,
            UUID vectorDatabaseId, JsonNode retrievalConfig) {
        return toParsedKnowledgeBase(kb, filePath, embeddingModelConfigRef, chunkingConfig, vectorDatabaseId, retrievalConfig,
                currentSources(kb));
    }

    /**
     * {@code sources}: structured, environment-independent (an upload by its stored file name, never
     * the absolute path) — parsed back and reconciled by a sync ({@link KbSourceReconciler}).
     */
    private ParsedKnowledgeBase toParsedKnowledgeBase(
            KnowledgeBaseEntity kb, String filePath, String embeddingModelConfigRef, Map<String, Object> chunkingConfig,
            UUID vectorDatabaseId, JsonNode retrievalConfig, List<ParsedKbSource> sources) {
        List<ParsedKbSource> sortedSources = KbSourceReconciler.sorted(sources);
        String vectorDatabaseSlug = vectorDatabaseId == null ? null
                : vectorDatabaseConnectionRepository.findById(vectorDatabaseId).map(vs -> vs.getSlug()).orElse(null);
        Map<String, Object> retrievalYaml = RetrievalSettingsResolver.toYaml(
                retrievalConfig, id -> rerankerConnectionRepository.findById(id).map(r -> r.getSlug()).orElse(null),
                modelRefs::yamlRef);
        return new ParsedKnowledgeBase(
                kb.getId().toString(), filePath, null, kb.getSlug(),
                embeddingModelConfigRef, chunkingConfig == null ? Map.of() : chunkingConfig, null,
                vectorDatabaseSlug, retrievalYaml, sortedSources);
    }

    /** Vectors are never migrated between stores: switching stores flags the KB for reindex. */
    private static void applyIntegrationFields(KnowledgeBaseEntity kb, UUID vectorDatabaseId, JsonNode retrievalConfig,
                                               boolean vectorDatabaseChanged) {
        kb.setVectorDatabaseId(vectorDatabaseId);
        kb.setRetrievalConfig(retrievalConfig);
        if (vectorDatabaseChanged) {
            kb.setNeedsReindex(true);
        }
    }
}
