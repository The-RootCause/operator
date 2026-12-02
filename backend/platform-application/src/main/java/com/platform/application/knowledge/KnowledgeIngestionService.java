package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.apikey.ApiKeyService;
import com.platform.application.audit.AuditService;
import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.domain.KbSourceType;
import com.platform.domain.ModelConfig;
import com.platform.githubsync.client.GitHubDataApiClient;
import com.platform.langchain4j.assembly.EmbeddingModelFactory;
import com.platform.langchain4j.util.JsonNodes;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KbDocumentEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbDocumentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import com.platform.langchain4j.integration.ClientSideFilteringEmbeddingStore;
import com.platform.langchain4j.integration.StoreMode;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import com.platform.application.outbound.OutboundUrlPolicy.BlockedOutboundTargetException;
import com.platform.application.outbound.PinnedHttpFetcher;
import org.apache.hc.core5.util.Timeout;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.kohsuke.github.GHContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The real "force refresh" behind {@code POST /api/v1/environments/{envId}/knowledge-bases/{kbId}/reindex}
 * — replaces the old {@code KnowledgeBaseQueryService.triggerReindex} simulation (which only
 * flipped every {@code kb_documents.status} to {@code PENDING} — no real worker ever picked those
 * up, per that method's own former javadoc). This class genuinely (a) re-fetches each source's
 * content — a git file via {@link GitHubDataApiClient}, a URL via the SSRF-safe
 * {@link PinnedHttpFetcher} GET (see {@link KnowledgeSourceUrlPolicy}), or (for {@link KbSourceType#UPLOADED_OBJECT}) reads the
 * file back off the local disk {@code KbUploadStorageService} wrote it to and extracts real text
 * from it (Apache PDFBox's {@code PDFTextStripper} for {@code .pdf}, a plain UTF-8 read for
 * {@code .txt}/{@code .md}) — (b) chunks it
 * ({@link TextChunker}), (c) embeds every chunk via {@link EmbeddingModelFactory} against the KB's
 * configured {@code ModelConfig}, and (d) upserts the result into the KB's
 * {@link PgVectorEmbeddingStore} table, replacing that source's previous vectors (filtered by a
 * {@code sourceId} metadata tag) rather than accumulating duplicates on repeated reindexes. Before
 * ingesting, a plain reindex also purges <b>orphans</b> — vectors of sources that no longer exist
 * ({@link #purgeOrphans}) — so a reindex always leaves exactly the current sources' vectors. All
 * removal goes through {@link KbVectorRemoval} (per-store strategy documented there).
 *
 * <p><b>Synchronous, not queued</b>: runs on the calling HTTP thread. Acceptable for this pass —
 * per-source content is small (seeded test data / a handful of docs/URLs) and there is no
 * background job runner in this codebase yet to hand it off to. Each source is fetched/embedded
 * independently and failures are captured per-source rather than aborting the whole call, so one
 * bad URL/missing file doesn't fail sources that would otherwise succeed. If source volume or
 * latency ever becomes a real problem, this is the seam to make async (return 202 immediately, add
 * a status field the frontend polls) — deliberately not done here per the task's own "use your
 * judgment" allowance.
 *
 * <p><b>Full rebuild vs. incremental</b>: a plain manual reindex (no config change) replaces only
 * each source's own previously-embedded vectors ({@code embeddingStore.removeAll(sourceId ==
 * ...)}) before re-adding them — safe because the table's dimension hasn't changed. But when the
 * KB's <em>embedding model</em> changes, the new model can have a different vector dimension than
 * what the existing pgvector table was created with — and pgvector fixes a table's dimension at
 * {@code CREATE TABLE} time with no migration path (confirmed by decompiling the pinned
 * {@code langchain4j-pgvector} jar: {@code createTable(true)} against an already-existing table is
 * a silent no-op, so the next {@code addAll} would fail at the Postgres level with a real
 * dimension-mismatch error). {@link #reindex(UUID, String, boolean)}'s {@code forceFullRebuild}
 * flag sidesteps this entirely by passing {@code dropTableFirst(true)} to the
 * {@link PgVectorEmbeddingStore} builder — the whole table is dropped and recreated fresh at the
 * new dimension before any source is re-ingested, which is also just correct behavior on its own
 * terms: vectors embedded by the old model are meaningless once retrieval uses a different model's
 * embedding space, so keeping them around wouldn't help anyone.
 */
@Service
public class KnowledgeIngestionService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIngestionService.class);
    private static final int DEFAULT_CHUNK_SIZE = 1000;
    private static final Timeout HTTP_TIMEOUT = Timeout.ofSeconds(15);
    private static final long MAX_CONTENT_BYTES = 2 * 1024 * 1024; // 2MB, plenty for a KB source doc

    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KbSourceRepository kbSourceRepository;
    private final KbDocumentRepository kbDocumentRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final ApiKeyService apiKeyService;

    /**
     * Per-environment key resolution for language-model connections (see
     * {@code ModelCredentialResolver}). Optional: when absent the legacy {@code api_keys} decrypt
     * path is used.
     */
    private final ObjectProvider<ModelCredentialResolver> modelCredentialResolver;

    private String resolveEmbeddingKey(ModelConfigEntity modelConfigEntity, UUID environmentId) {
        ModelCredentialResolver resolver = modelCredentialResolver.getIfAvailable();
        if (resolver != null) {
            return resolver.resolveApiKey(modelConfigEntity, environmentId);
        }
        return modelConfigEntity.getApiKeyId() != null ? apiKeyService.decrypt(modelConfigEntity.getApiKeyId()) : "";
    }
    private final EmbeddingModelFactory embeddingModelFactory;
    private final GitHubDataApiClient gitHubDataApiClient;
    private final AuditService auditService;
    private final DataSource dataSource;
    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final PinnedHttpFetcher urlFetcher;
    private final KbUploadStorageService uploadStorageService;

    public KnowledgeIngestionService(
            KnowledgeBaseRepository knowledgeBaseRepository,
            KbSourceRepository kbSourceRepository,
            KbDocumentRepository kbDocumentRepository,
            ModelConfigRepository modelConfigRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            ApiKeyService apiKeyService,
            EmbeddingModelFactory embeddingModelFactory,
            GitHubDataApiClient gitHubDataApiClient,
            AuditService auditService,
            DataSource dataSource,
            KnowledgeRetrievalService knowledgeRetrievalService,
            KbUploadStorageService uploadStorageService,
            KnowledgeSourceUrlPolicy urlPolicy,
            ObjectProvider<ModelCredentialResolver> modelCredentialResolver) {
        this.modelCredentialResolver = modelCredentialResolver;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.kbSourceRepository = kbSourceRepository;
        this.kbDocumentRepository = kbDocumentRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.apiKeyService = apiKeyService;
        this.embeddingModelFactory = embeddingModelFactory;
        this.gitHubDataApiClient = gitHubDataApiClient;
        this.auditService = auditService;
        this.dataSource = dataSource;
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.uploadStorageService = uploadStorageService;
        this.urlFetcher = new PinnedHttpFetcher(urlPolicy, HTTP_TIMEOUT, MAX_CONTENT_BYTES);
    }

    /** Plain manual reindex — never forces a full table rebuild (see class javadoc). */
    public KnowledgeBaseReindexResult reindex(UUID kbId, String actorPrincipalId) {
        return reindex(kbId, actorPrincipalId, false);
    }

    /**
     * @param forceFullRebuild when {@code true}, drops and recreates the KB's pgvector table
     *                         before re-ingesting any source (see class javadoc) — pass
     *                         {@code true} only when the KB's embedding model itself just changed.
     */
    public KnowledgeBaseReindexResult reindex(UUID kbId, String actorPrincipalId, boolean forceFullRebuild) {
        KnowledgeBaseEntity kb = knowledgeBaseRepository.findById(kbId)
                .orElseThrow(() -> new IllegalArgumentException("Knowledge base not found: " + kbId));
        List<KbSourceEntity> sources = kbSourceRepository.findByKnowledgeBaseId(kbId);

        if (sources.isEmpty()) {
            // No source left: whatever the store still holds for this KB is orphaned.
            if (KnowledgeVectorCleanupService.hasIndex(kb)) {
                try {
                    KbVectorRemoval.remove(knowledgeRetrievalService.storeFor(kb, 0, StoreMode.READ),
                            KbVectorRemoval.orphanFilter(kb, List.of()), kb.getEmbeddingDimension());
                } catch (RuntimeException e) {
                    log.warn("Could not purge the vectors of source-less knowledge base {}: {}", kbId, e.getMessage());
                }
            }
            return new KnowledgeBaseReindexResult("skipped", 0, 0, kb.getLastRefreshedAt(), List.of("Knowledge base has no sources configured"));
        }
        if (kb.getEmbeddingModelConfigId() == null) {
            return new KnowledgeBaseReindexResult("skipped", 0, 0, kb.getLastRefreshedAt(), List.of("Knowledge base has no embedding model configured"));
        }
        ModelConfigEntity modelConfigEntity = modelConfigRepository.findById(kb.getEmbeddingModelConfigId())
                .orElse(null);
        if (modelConfigEntity == null) {
            return new KnowledgeBaseReindexResult("skipped", 0, 0, kb.getLastRefreshedAt(),
                    List.of("Configured embedding model config no longer exists"));
        }

        EmbeddingModel embeddingModel;
        try {
            String decryptedApiKey = resolveEmbeddingKey(modelConfigEntity, kb.getEnvironmentId());
            embeddingModel = embeddingModelFactory.createEmbeddingModel(toDomainModelConfig(modelConfigEntity), decryptedApiKey);
        } catch (RuntimeException e) {
            log.warn("Cannot build embedding model for knowledge base {}: {}", kbId, e.getMessage());
            return new KnowledgeBaseReindexResult("skipped", 0, sources.size(), kb.getLastRefreshedAt(),
                    List.of("Could not build embedding model: " + e.getMessage()));
        }

        int dimension;
        try {
            // NOTE: dimension() is where a network round-trip to the embedding provider
            // actually happens (LangChain4j's DimensionAwareEmbeddingModel embeds a dummy
            // string to infer the dimension when it isn't statically known) — this is the
            // real point of failure when the provider is unreachable, not the
            // createEmbeddingModel(...) call above, which only builds a client object.
            dimension = embeddingModel.dimension();
        } catch (RuntimeException e) {
            log.warn("Cannot connect to embedding provider for knowledge base {}: {}", kbId, e.getMessage());
            return new KnowledgeBaseReindexResult("skipped", 0, sources.size(), kb.getLastRefreshedAt(),
                    List.of("Could not connect to embedding provider: " + e.getMessage()));
        }
        EmbeddingStore<TextSegment> embeddingStore;
        try {
            // The KB's own vector store connection (null = built-in pgvector on vectorStoreRef's
            // table, created on demand). Ingestion owns the collection/table lifecycle: WRITE
            // creates it if missing; REBUILD (embedding model changed) drops + recreates it at the
            // new dimension — see class javadoc. Retrieval only ever opens it READ.
            embeddingStore = knowledgeRetrievalService.storeFor(kb, dimension, forceFullRebuild ? StoreMode.REBUILD : StoreMode.WRITE);
            if (forceFullRebuild && kb.getVectorDatabaseId() != null) {
                // Shared vector database collection: never dropped — remove just this KB's vectors.
                KbVectorRemoval.remove(embeddingStore, KnowledgeRetrievalService.kbFilter(kb), dimension);
            } else if (!forceFullRebuild) {
                purgeOrphans(kb, embeddingStore, sources, dimension);
            }
        } catch (RuntimeException e) {
            log.warn("Cannot open vector store for knowledge base {}: {}", kbId, e.getMessage());
            return new KnowledgeBaseReindexResult("skipped", 0, sources.size(), kb.getLastRefreshedAt(),
                    List.of("Could not open the knowledge base's vector store: " + e.getMessage()));
        }

        EnvironmentEntity environment = environmentRepository.findById(kb.getEnvironmentId()).orElse(null);
        ProjectEntity project = environment == null ? null : projectRepository.findById(environment.getProjectId()).orElse(null);

        int processed = 0;
        int failed = 0;
        List<String> errors = new ArrayList<>();
        for (KbSourceEntity source : sources) {
            try {
                ingestSource(kb, source, embeddingModel, embeddingStore, dimension, environment, project);
                processed++;
            } catch (RuntimeException e) {
                failed++;
                String message = "Source " + source.getId() + " (" + source.getSourceType() + " " + source.getUri() + "): " + e.getMessage();
                errors.add(message);
                log.warn("Knowledge base {} reindex: {}", kbId, message);
                markSourceFailed(source);
            }
        }

        Instant now = Instant.now();
        kb.setLastRefreshedAt(now);
        kb.setUpdatedAt(now);
        kb.setEmbeddingDimension(dimension);
        if (failed == 0) {
            // Every source landed in the (possibly newly selected) store.
            kb.setNeedsReindex(false);
        }
        knowledgeBaseRepository.save(kb);

        UUID orgId = project == null ? null : project.getOrganizationId();
        UUID projectId = project == null ? null : project.getId();
        auditService.record(ActorType.USER, actorPrincipalId, "knowledgeBase.reindexed", "knowledgeBase", kbId,
                null, null, null, null, orgId, projectId, kb.getEnvironmentId());

        return new KnowledgeBaseReindexResult("completed", processed, failed, now, errors);
    }

    /**
     * Not {@code @Transactional}: called via {@code this.ingestSource(...)} from {@link #reindex},
     * so a Spring proxy-based transaction wouldn't apply to the call anyway (self-invocation
     * bypasses the proxy) — each repository save below commits independently instead, which is
     * fine here since sources are processed (and can fail) one at a time regardless.
     */
    private void ingestSource(KnowledgeBaseEntity kb, KbSourceEntity source, EmbeddingModel embeddingModel,
                               EmbeddingStore<TextSegment> embeddingStore, int dimension,
                               EnvironmentEntity environment, ProjectEntity project) {
        KbSourceType sourceType = parseSourceType(source.getSourceType());
        String content = fetchContent(source, sourceType, environment, project);

        int chunkSize = JsonNodes.asInt(loadChunkingConfig(source), "chunkSize", DEFAULT_CHUNK_SIZE);
        List<String> chunks = TextChunker.chunk(content, chunkSize);
        if (chunks.isEmpty()) {
            throw new IllegalStateException("Fetched content was empty");
        }

        // Replace this source's previously-embedded vectors rather than accumulating duplicates.
        KbVectorRemoval.Outcome replaced = KbVectorRemoval.remove(embeddingStore, KbVectorRemoval.sourceFilter(kb, source.getId()), dimension);
        if (!replaced.removed()) {
            log.warn("Previous vectors of source {} could not be removed ({}); re-ingest appends", source.getId(), replaced);
        }

        List<TextSegment> segments = new ArrayList<>();
        for (String chunkText : chunks) {
            Metadata metadata = new Metadata()
                    .put("sourceId", source.getId().toString())
                    .put("sourceUri", String.valueOf(source.getUri()))
                    // Scopes this KB's vectors inside a vector database collection shared by several KBs.
                    .put(KnowledgeRetrievalService.KB_METADATA_KEY, source.getKnowledgeBaseId().toString());
            segments.add(TextSegment.from(chunkText, metadata));
        }
        Response<List<Embedding>> embeddingResponse = embeddingModel.embedAll(segments);
        embeddingStore.addAll(embeddingResponse.content(), segments);

        source.setChecksum(sourceType == KbSourceType.UPLOADED_OBJECT ? uploadChecksum(source, content) : sha256Hex(content));
        source.setLastIngestedCommitSha(environment == null ? null : environment.getHeadCommitSha());
        kbSourceRepository.save(source);

        List<KbDocumentEntity> existing = kbDocumentRepository.findByKbSourceId(source.getId());
        kbDocumentRepository.deleteAll(existing);
        kbDocumentRepository.save(KbDocumentEntity.builder()
                .kbSourceId(source.getId())
                .status("READY")
                .chunkCount(chunks.size())
                .lastEmbeddedAt(Instant.now())
                .build());
    }

    /**
     * Removes the KB's vectors whose {@code sourceId} is no longer one of its sources — left by a
     * source deleted while its store was unreachable, or before source delete removed vectors at
     * all. This is what makes a plain reindex clean up a KB with stale vectors. When the store
     * can't delete by {@code sourceId NOT IN (...)} (e.g. Weaviate's filter mapper has no
     * {@code isNotIn}), the whole KB is purged instead and every source re-ingested below.
     */
    static void purgeOrphans(KnowledgeBaseEntity kb, EmbeddingStore<TextSegment> store, List<KbSourceEntity> sources, int dimension) {
        List<UUID> live = sources.stream().map(KbSourceEntity::getId).toList();
        KbVectorRemoval.Outcome outcome = KbVectorRemoval.remove(store, KbVectorRemoval.orphanFilter(kb, live), dimension);
        // Remove-by-ids is only complete when the store filters searches natively; a client-side
        // filtered store (Weaviate, Vespa) only sees a window of the collection.
        if (outcome == KbVectorRemoval.Outcome.REMOVED
                || (outcome == KbVectorRemoval.Outcome.REMOVED_BY_IDS && !(store instanceof ClientSideFilteringEmbeddingStore))) {
            return;
        }
        KbVectorRemoval.Outcome purge = KbVectorRemoval.remove(store, KbVectorRemoval.orphanFilter(kb, List.of()), dimension);
        log.info("Knowledge base {}: orphan purge by sourceId was {}, purged all its vectors before re-ingest instead ({})",
                kb.getId(), outcome, purge);
    }

    private void markSourceFailed(KbSourceEntity source) {
        List<KbDocumentEntity> existing = kbDocumentRepository.findByKbSourceId(source.getId());
        kbDocumentRepository.deleteAll(existing);
        kbDocumentRepository.save(KbDocumentEntity.builder()
                .kbSourceId(source.getId())
                .status("FAILED")
                .chunkCount(0)
                .lastEmbeddedAt(Instant.now())
                .build());
    }

    /** {@code chunkingConfig} lives on the parent KB, not the source — fetched fresh here in case a concurrent edit changed it mid-reindex. */
    private JsonNode loadChunkingConfig(KbSourceEntity source) {
        return knowledgeBaseRepository.findById(source.getKnowledgeBaseId())
                .map(KnowledgeBaseEntity::getChunkingConfig)
                .orElse(null);
    }

    private String fetchContent(KbSourceEntity source, KbSourceType sourceType, EnvironmentEntity environment, ProjectEntity project) {
        return switch (sourceType) {
            case GIT_FILE -> fetchGitFile(source, environment, project);
            case URL -> fetchUrl(source.getUri());
            case UPLOADED_OBJECT -> fetchUploadedObject(source);
        };
    }

    /**
     * Reads an {@code UPLOADED_OBJECT} source's file back off the local disk
     * {@code KbUploadStorageService} wrote it to ({@code source.getUri()} is that file's absolute
     * path — see that class's javadoc) and extracts real text from it, dispatching on the file's
     * own extension the same way {@link KbUploadedFileTypes} validated it at upload time.
     *
     * <p>The path goes through {@link KbUploadStorageService#resolveStoredFile} first: normalized,
     * real-pathed (symlinks followed) and required to be inside the uploads root. A row pointing
     * anywhere else on disk (written before the JSON API stopped accepting {@code UPLOADED_OBJECT})
     * fails just this source with a logged warning — never the whole reindex, and never a read.
     */
    private String fetchUploadedObject(KbSourceEntity source) {
        Path path;
        try {
            path = uploadStorageService.resolveStoredFile(source.getUri());
        } catch (IllegalStateException e) {
            log.warn("Refusing to ingest UPLOADED_OBJECT source {} of knowledge base {}: {} (uri {})",
                    source.getId(), source.getKnowledgeBaseId(), e.getMessage(), source.getUri());
            throw new IllegalStateException("Uploaded file refused: " + e.getMessage());
        }
        String extension = KbUploadedFileTypes.extensionOf(path.getFileName().toString());
        if (!KbUploadedFileTypes.ALLOWED_EXTENSIONS.contains(extension)) {
            throw new IllegalStateException(
                    "Unsupported uploaded file extension '" + extension + "' for source " + source.getId());
        }
        try {
            if (Files.size(path) > KbUploadStorageService.MAX_UPLOAD_BYTES) {
                throw new IllegalStateException("Uploaded file exceeds the upload size limit");
            }
            return switch (extension) {
                case "pdf" -> extractPdfText(path);
                case "txt", "md" -> Files.readString(path, StandardCharsets.UTF_8);
                default -> throw new IllegalStateException(
                        "Unsupported uploaded file extension '" + extension + "' for source " + source.getId());
            };
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read uploaded file: " + e.getMessage(), e);
        }
    }

    /**
     * Real PDF text extraction via Apache PDFBox's {@link PDFTextStripper} — not a stub/mock.
     * Package-private (rather than {@code private}) purely so
     * {@code KnowledgeIngestionServiceUploadedObjectTest} can exercise it directly against a real,
     * in-test-generated PDF, the same "pure testable core" pattern {@link #extractReadableText}
     * already uses for the URL/HTML extraction path.
     */
    static String extractPdfText(Path path) throws IOException {
        try (PDDocument document = Loader.loadPDF(path.toFile())) {
            return new PDFTextStripper().getText(document);
        }
    }

    /**
     * The same PDFBox extraction for in-memory bytes — reused by the V4 runtime's {@code file}
     * action ({@code runtime.RuntimeAttachmentService}) so attachments and KB uploads extract alike.
     */
    public static String extractPdfText(byte[] pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(document);
        }
    }

    private String fetchGitFile(KbSourceEntity source, EnvironmentEntity environment, ProjectEntity project) {
        String repoPath;
        try {
            repoPath = KbSourceService.requireRepoRelativePath(source.getUri());
        } catch (IllegalArgumentException e) {
            log.warn("Refusing to ingest GIT_FILE source {} of knowledge base {}: {}", source.getId(), source.getKnowledgeBaseId(), e.getMessage());
            throw new IllegalStateException("Git file path refused: " + e.getMessage());
        }
        if (project == null || project.getGithubRepoOwner() == null || project.getGithubRepoName() == null
                || project.getGithubRepoOwner().isBlank() || project.getGithubRepoName().isBlank()) {
            throw new IllegalStateException("Project has no GitHub repository configured");
        }
        GHContent content = gitHubDataApiClient.fileContentOrNull(
                project.getGithubRepoOwner(), project.getGithubRepoName(), repoPath, environment.getBranchName());
        if (content == null) {
            throw new IllegalStateException("File not found in repo: " + source.getUri() + "@" + environment.getBranchName());
        }
        try {
            return content.getContent();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read file content: " + e.getMessage(), e);
        }
    }

    /**
     * SSRF-safe fetch (see {@link PinnedHttpFetcher}/{@link KnowledgeSourceUrlPolicy}): http/https
     * only, every resolved address vetted and pinned (DNS-rebinding safe), redirects followed by
     * hand with each hop re-validated, body capped at {@link #MAX_CONTENT_BYTES}.
     */
    private String fetchUrl(String uri) {
        PinnedHttpFetcher.Fetched fetched;
        try {
            fetched = urlFetcher.get(uri);
        } catch (BlockedOutboundTargetException e) {
            log.warn("Refusing to fetch URL knowledge source {}: {}", uri, e.getMessage());
            throw new IllegalStateException("URL refused: " + e.getMessage());
        }
        return extractReadableText(fetched.body(), fetched.finalUri().toString(), fetched.contentType());
    }

    /**
     * Runs an HTML response body through jsoup to extract genuinely readable text ({@code
     * Jsoup.parse(html, baseUri).text()}) instead of chunking/embedding raw markup verbatim (the
     * old behavior). Only applied when the response actually looks like HTML — by
     * {@code Content-Type} header, or (that header being absent/wrong on some servers) by sniffing
     * the body's own leading bytes for a doctype/{@code <html} tag — so a plain-text/Markdown/JSON
     * URL source's content is left completely untouched; jsoup's HTML5 parser is lenient enough to
     * not error on non-HTML input, but running it unconditionally would still risk mangling
     * meaningful {@code <}/{@code >} characters in, say, a JSON or code-sample source, so this stays
     * deliberately conditional rather than "always parse everything".
     */
    static String extractReadableText(String body, String sourceUri, String contentType) {
        if (body == null || body.isBlank()) {
            return body;
        }
        boolean looksLikeHtml = (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("html"))
                || looksLikeHtmlBody(body);
        if (!looksLikeHtml) {
            return body;
        }
        String text = Jsoup.parse(body, sourceUri).text();
        // Fall back to the raw body on the (unlikely) chance extraction produced nothing usable —
        // better to embed raw markup than to fail the whole source over an empty result.
        return text.isBlank() ? body : text;
    }

    private static boolean looksLikeHtmlBody(String body) {
        String sniff = body.stripLeading();
        if (sniff.length() > 512) {
            sniff = sniff.substring(0, 512);
        }
        String lower = sniff.toLowerCase(Locale.ROOT);
        return lower.startsWith("<!doctype html") || lower.startsWith("<html") || lower.contains("<html");
    }

    private static KbSourceType parseSourceType(String raw) {
        try {
            return KbSourceType.valueOf(raw);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new IllegalStateException("Unknown sourceType: " + raw);
        }
    }

    /**
     * An upload's checksum is the sha256 of its <b>bytes</b> — the key of its content-addressed blob
     * ({@link KbUploadStorageService#keepBlob}, which also backfills the blob for an upload stored
     * before blobs existed). Falls back to the extracted text's hash if the file can't be hashed.
     */
    private String uploadChecksum(KbSourceEntity source, String content) {
        try {
            String sha256 = uploadStorageService.keepBlob(source.getKnowledgeBaseId(),
                    uploadStorageService.resolveStoredFile(source.getUri()));
            if (sha256 != null) {
                return sha256;
            }
        } catch (RuntimeException e) {
            log.warn("Could not hash uploaded source {}: {}", source.getId(), e.getMessage());
        }
        return sha256Hex(content);
    }

    private static String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ModelConfig toDomainModelConfig(ModelConfigEntity entity) {
        return new ModelConfig(entity.getId(), entity.getProjectId(), entity.getProvider(),
                entity.getModelName(), entity.getParams(), entity.getApiKeyId(),
                entity.getFallbackModelConfigId(), entity.getMaxRetries(), entity.getRetryInitialDelayMs(),
                entity.getRetryBackoffMultiplier());
    }
}
