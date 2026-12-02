package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.agent.RelationWriteResult;
import com.platform.application.audit.AuditService;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.KbSourceType;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KbDocumentEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbDocumentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.ParsedKbSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Full CRUD over a knowledge base's sources, through the same change path as every other definition
 * write ({@code KnowledgeBaseSourcesWriter#proposeKnowledgeBaseSourcesChange}): kb.yaml's structured
 * {@code sources:} list is written first, and the {@code kb_sources} rows change only on a direct
 * commit or a gitless write (which also moves the KB's version token). On a protected branch the
 * edit is a pull request and the rows stay as served until the merge resync reconciles them
 * ({@code KbSourceReconciler}); a stale base changes nothing (409). Only an upload's bytes are
 * stored up front (they have to exist for anyone to merge them; see {@link KbUploadStorageService}'s
 * content-addressed blobs).
 *
 * <p>A source's content is not fetched here — only its ref ({@link KbSourceType} + {@code uri}) is
 * recorded. Content is fetched/embedded lazily, on demand, by {@link KnowledgeIngestionService}'s
 * reindex pass.
 */
@Service
public class KbSourceService {

    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KbSourceRepository kbSourceRepository;
    private final KbDocumentRepository kbDocumentRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final KbUploadStorageService uploadStorageService;
    private final KnowledgeSourceUrlPolicy urlPolicy;

    /** Removes a deleted source's vectors (optional). */
    private final ObjectProvider<KnowledgeVectorCleanupService> vectorCleanup;

    /**
     * The knowledge base's git change path (optional; absent = rows applied directly). Resolved at use:
     * the change path depends back on this service's collaborators.
     */
    private final ObjectProvider<GitChangeProposalService> changeProposals;

    public KbSourceService(
            KnowledgeBaseRepository knowledgeBaseRepository,
            KbSourceRepository kbSourceRepository,
            KbDocumentRepository kbDocumentRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            AuditService auditService,
            ObjectMapper objectMapper,
            KbUploadStorageService uploadStorageService,
            KnowledgeSourceUrlPolicy urlPolicy,
            ObjectProvider<KnowledgeVectorCleanupService> vectorCleanup,
            ObjectProvider<GitChangeProposalService> changeProposals) {
        this.vectorCleanup = vectorCleanup;
        this.changeProposals = changeProposals;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.kbSourceRepository = kbSourceRepository;
        this.kbDocumentRepository = kbDocumentRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.uploadStorageService = uploadStorageService;
        this.urlPolicy = urlPolicy;
    }

    /**
     * Adds a {@code URL}/{@code GIT_FILE} source. {@code value} is the new row (null when the change
     * went to a pull request: nothing is served until it merges).
     */
    @Transactional
    public RelationWriteResult<KbSourceView> create(UUID kbId, String sourceTypeRaw, String uri, String actorPrincipalId) {
        KnowledgeBaseEntity kb = requireKb(kbId);
        KbSourceType sourceType = parseSourceType(sourceTypeRaw);
        rejectUploadedObjectViaJson(sourceType);
        String ref = validateRef(sourceType, uri);
        List<ParsedKbSource> current = currentSources(kbId);
        ParsedKbSource added = new ParsedKbSource(ParsedKbSource.typeOf(sourceType.name()), ref, null);
        requireNew(current, added);

        KbSourceView[] created = new KbSourceView[1];
        ChangeProposalResult change = propose(kb, plus(current, List.of(added)), actorPrincipalId,
                () -> created[0] = insertRow(kb, sourceType.name(), ref, null, actorPrincipalId));
        return new RelationWriteResult<>(created[0], change);
    }

    private KbSourceView insertRow(KnowledgeBaseEntity kb, String sourceType, String uri, String checksum, String actorPrincipalId) {
        KbSourceEntity saved = kbSourceRepository.save(KbSourceEntity.builder()
                .knowledgeBaseId(kb.getId())
                .sourceType(sourceType)
                .uri(uri)
                .checksum(checksum)
                .build());
        audit(kb, "knowledgeBaseSource.created", saved.getId(), null, toAfterJson(saved), actorPrincipalId);
        return toView(saved);
    }

    /** One item's outcome from {@link #createBatch}: exactly one of {@code source}/{@code error} is set (or neither, for a pull request). */
    public record BatchItemResult(String uri, boolean success, KbSourceView source, String error) {
    }

    /** {@link #createBatch}'s outcome: per-URL results, and how the accepted ones were written. */
    public record BatchResult(List<BatchItemResult> results, ChangeProposalResult change) {
    }

    /**
     * Batch-creates one {@code URL}-kind source per entry in {@code urls}. Each URL is validated
     * independently — a malformed/duplicate/blank entry fails only itself, never the batch — and the
     * accepted ones go through the knowledge base's change path as <b>one</b> kb.yaml write (a
     * single commit or pull request). {@code success} means "accepted"; {@code source} is set when
     * the rows were written right away (direct commit / gitless).
     */
    @Transactional
    public BatchResult createBatch(UUID kbId, List<String> urls, String actorPrincipalId) {
        KnowledgeBaseEntity kb = requireKb(kbId); // fail fast once on a bad kbId, rather than reporting the same error per URL
        if (urls == null || urls.isEmpty()) {
            throw new IllegalArgumentException("urls must be a non-empty list");
        }
        List<ParsedKbSource> current = currentSources(kbId);
        List<ParsedKbSource> accepted = new ArrayList<>();
        List<String> acceptedUris = new ArrayList<>();
        List<BatchItemResult> results = new ArrayList<>();
        for (String rawUrl : urls) {
            String url = rawUrl == null ? null : rawUrl.strip();
            try {
                String ref = validateRef(KbSourceType.URL, url);
                ParsedKbSource source = new ParsedKbSource(ParsedKbSource.URL, ref, null);
                requireNew(plus(current, accepted), source);
                accepted.add(source);
                acceptedUris.add(ref);
                results.add(null); // filled below
            } catch (RuntimeException e) {
                results.add(new BatchItemResult(url, false, null, e.getMessage()));
            }
        }
        if (accepted.isEmpty()) {
            return new BatchResult(results, null);
        }
        Map<String, KbSourceView> created = new HashMap<>();
        ChangeProposalResult change = propose(kb, plus(current, accepted), actorPrincipalId, () -> {
            for (String uri : acceptedUris) {
                created.put(uri, insertRow(kb, KbSourceType.URL.name(), uri, null, actorPrincipalId));
            }
        });
        boolean written = change instanceof ChangeProposalResult.DirectCommit || change instanceof ChangeProposalResult.PullRequest;
        int next = 0;
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i) == null) {
                String uri = acceptedUris.get(next++);
                results.set(i, written
                        ? new BatchItemResult(uri, true, created.get(uri), null)
                        : new BatchItemResult(uri, false, null, "The knowledge base changed underneath; reload and retry."));
            }
        }
        return new BatchResult(results, change);
    }

    /**
     * Real file upload for an {@code UPLOADED_OBJECT}-kind source: stores {@code file} to local
     * disk via {@link KbUploadStorageService} (validates extension/size — throws {@link
     * IllegalArgumentException} on rejection, this codebase's established 400 convention; keeps the
     * content-addressed blob), then proposes the source (kb.yaml {@code {type: upload, name,
     * sha256}}) through the knowledge base's change path. The row (uri = the file's absolute path,
     * checksum = the bytes' sha256) is written on a direct commit / gitless write; for a pull request
     * the file stays in the KB's upload directory for the merge resync to pick up. A stale base or a
     * failure removes the stored file again (the blob stays; it is harmless and content-addressed).
     */
    @Transactional
    public RelationWriteResult<KbSourceView> createUploadedSource(UUID kbId, MultipartFile file, String actorPrincipalId) {
        KnowledgeBaseEntity kb = requireKb(kbId);
        KbUploadStorageService.StoredFile stored = uploadStorageService.store(kbId, file);
        String name = Path.of(stored.absolutePath()).getFileName().toString();
        ParsedKbSource added = new ParsedKbSource(ParsedKbSource.UPLOAD, name, stored.sha256());
        KbSourceView[] created = new KbSourceView[1];
        ChangeProposalResult change;
        try {
            change = propose(kb, plus(currentSources(kbId), List.of(added)), actorPrincipalId,
                    () -> created[0] = insertRow(kb, KbSourceType.UPLOADED_OBJECT.name(), stored.absolutePath(),
                            stored.sha256(), actorPrincipalId));
        } catch (RuntimeException e) {
            deleteQuietly(stored.absolutePath());
            throw e;
        }
        if (change instanceof ChangeProposalResult.StaleBase) {
            deleteQuietly(stored.absolutePath());
        }
        return new RelationWriteResult<>(created[0], change);
    }

    private static void deleteQuietly(String path) {
        try {
            Files.deleteIfExists(Path.of(path));
        } catch (IOException | RuntimeException ignored) {
            // an orphaned upload file is only disk space
        }
    }

    /**
     * Re-points a {@code URL}/{@code GIT_FILE} source. An uploaded file can't be changed (re-sending
     * it unchanged is a no-op). A ref change goes through the change path like {@link #create}; the
     * row (and its old vectors) change only when it is applied.
     */
    @Transactional
    public RelationWriteResult<KbSourceView> update(UUID kbId, UUID sourceId, String sourceTypeRaw, String uri, String actorPrincipalId) {
        KnowledgeBaseEntity kb = requireKb(kbId);
        KbSourceEntity source = requireSource(kbId, sourceId);
        KbSourceType sourceType = parseSourceType(sourceTypeRaw);
        boolean wasUploaded = KbSourceType.UPLOADED_OBJECT.name().equals(source.getSourceType());
        if (wasUploaded) {
            // An uploaded file's uri is the server-side path the upload endpoint chose; it can't be
            // re-pointed or re-typed. Re-sending it unchanged is a harmless no-op.
            if (sourceType != KbSourceType.UPLOADED_OBJECT || uri == null || !uri.equals(source.getUri())) {
                throw new InvalidFieldException(sourceType == KbSourceType.UPLOADED_OBJECT ? "uri" : "sourceType",
                        "An uploaded file source can't be changed. Delete it and upload a new file instead.");
            }
            return new RelationWriteResult<>(toView(source), unchanged(kb));
        }
        rejectUploadedObjectViaJson(sourceType);
        String ref = validateRef(sourceType, uri);
        boolean refChanged = !sourceType.name().equals(source.getSourceType()) || !ref.equals(source.getUri());
        if (!refChanged) {
            return new RelationWriteResult<>(toView(source), unchanged(kb));
        }
        ParsedKbSource old = KbSourceReconciler.toParsed(source);
        ParsedKbSource replacement = new ParsedKbSource(ParsedKbSource.typeOf(sourceType.name()), ref, null);
        List<ParsedKbSource> rest = minus(currentSources(kbId), old);
        requireNew(rest, replacement);

        KbSourceView[] updated = new KbSourceView[1];
        ChangeProposalResult change = propose(kb, plus(rest, List.of(replacement)), actorPrincipalId, () -> {
            var before = toAfterJson(source);
            source.setSourceType(sourceType.name());
            source.setUri(ref);
            // The ref changed out from under whatever was last ingested; the next reindex must
            // re-fetch rather than trust a checksum/commit sha computed against the old ref.
            source.setChecksum(null);
            source.setLastIngestedCommitSha(null);
            KbSourceEntity saved = kbSourceRepository.save(source);
            KnowledgeVectorCleanupService cleanup = vectorCleanup.getIfAvailable();
            if (cleanup != null) {
                // The old ref's content must not keep answering under this source id until the next reindex.
                cleanup.sourceDeleted(kb, sourceId);
            }
            audit(kb, "knowledgeBaseSource.updated", saved.getId(), before, toAfterJson(saved), actorPrincipalId);
            updated[0] = toView(saved);
        });
        return new RelationWriteResult<>(updated[0], change);
    }

    /** Removes a source through the change path; the row and its vectors go when it is applied. */
    @Transactional
    public RelationWriteResult<Void> delete(UUID kbId, UUID sourceId, String actorPrincipalId) {
        KnowledgeBaseEntity kb = requireKb(kbId);
        KbSourceEntity source = requireSource(kbId, sourceId);
        ChangeProposalResult change = propose(kb, minus(currentSources(kbId), KbSourceReconciler.toParsed(source)),
                actorPrincipalId, () -> {
                    var before = toAfterJson(source);
                    // kb_documents.kb_source_id has ON DELETE CASCADE, so its rows go with it at the DB level.
                    kbSourceRepository.deleteById(sourceId);
                    // Its vectors (tagged sourceId + knowledgeBaseId at ingest) go too, after commit.
                    KnowledgeVectorCleanupService cleanup = vectorCleanup.getIfAvailable();
                    if (cleanup != null) {
                        cleanup.sourceDeleted(kb, sourceId);
                    }
                    audit(kb, "knowledgeBaseSource.deleted", sourceId, before, null, actorPrincipalId);
                });
        return new RelationWriteResult<>(null, change);
    }

    /** The KB's sources in kb.yaml form. */
    private List<ParsedKbSource> currentSources(UUID kbId) {
        return kbSourceRepository.findByKnowledgeBaseId(kbId).stream().map(KbSourceReconciler::toParsed).toList();
    }

    private ChangeProposalResult propose(KnowledgeBaseEntity kb, List<ParsedKbSource> desired, String actorPrincipalId,
                                         Runnable applyRows) {
        GitChangeProposalService proposals = changeProposals.getIfAvailable();
        if (proposals == null) { // no git path wired: apply directly
            applyRows.run();
            return new ChangeProposalResult.DirectCommit(null, null);
        }
        return proposals.proposeKnowledgeBaseSourcesChange(kb.getId(), desired, actorPrincipalId, applyRows);
    }

    private static ChangeProposalResult unchanged(KnowledgeBaseEntity kb) {
        return new ChangeProposalResult.DirectCommit(kb.getSourceCommitSha(), kb.getSourceBlobSha());
    }

    private static List<ParsedKbSource> plus(List<ParsedKbSource> list, List<ParsedKbSource> more) {
        List<ParsedKbSource> out = new ArrayList<>(list);
        out.addAll(more);
        return out;
    }

    private static List<ParsedKbSource> minus(List<ParsedKbSource> list, ParsedKbSource removed) {
        return list.stream().filter(s -> !sameSource(s, removed)).toList();
    }

    private static boolean sameSource(ParsedKbSource a, ParsedKbSource b) {
        return Objects.equals(a.type(), b.type()) && Objects.equals(a.ref(), b.ref());
    }

    /** kb.yaml lists a source once (type + ref is its identity), so a duplicate is a 400. */
    private static void requireNew(List<ParsedKbSource> existing, ParsedKbSource added) {
        if (existing.stream().anyMatch(s -> sameSource(s, added))) {
            throw new InvalidFieldException("uri", "This knowledge base already has that source.");
        }
    }

    private KbSourceType parseSourceType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("sourceType is required (one of: GIT_FILE, URL, UPLOADED_OBJECT)");
        }
        try {
            return KbSourceType.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown sourceType '" + raw + "' — must be one of: GIT_FILE, URL, UPLOADED_OBJECT");
        }
    }

    /**
     * {@code UPLOADED_OBJECT} sources only come from the multipart upload endpoint
     * ({@link #createUploadedSource}), which picks the stored path itself. Accepting one from the
     * JSON API let a caller name any server file ({@code /etc/passwd.txt}, a mounted secret ending
     * in {@code .md}) and read it back through retrieval.
     */
    private static void rejectUploadedObjectViaJson(KbSourceType sourceType) {
        if (sourceType == KbSourceType.UPLOADED_OBJECT) {
            throw new InvalidFieldException("sourceType",
                    "UPLOADED_OBJECT sources can only be created by uploading a file (POST .../sources/upload).");
        }
    }

    /** @return the uri to store, validated for its source type */
    private String validateRef(KbSourceType sourceType, String uri) {
        requireNonBlankUri(uri);
        return switch (sourceType) {
            case URL -> urlPolicy.validateForSave(uri);
            case GIT_FILE -> requireRepoRelativePath(uri);
            case UPLOADED_OBJECT -> throw new InvalidFieldException("sourceType", "UPLOADED_OBJECT is upload-only");
        };
    }

    /**
     * A {@code GIT_FILE} uri must be a plain repo-relative path ({@code docs/faq.md}): no leading
     * {@code /} or drive letter, no {@code .}/{@code ..} segments, no backslashes, query/fragment
     * characters or control characters. It is sent to the git provider's contents API, so a
     * traversal could otherwise reach other API paths with the platform's credentials.
     *
     * @return the trimmed path
     * @throws InvalidFieldException (field {@code uri}) when it isn't one
     */
    public static String requireRepoRelativePath(String uri) {
        if (uri == null || uri.isBlank()) {
            throw new InvalidFieldException("uri", "Enter the file's path in the repository, e.g. docs/faq.md.");
        }
        String path = uri.trim();
        String invalid = "The file path must be relative to the repository root, e.g. docs/faq.md.";
        if (path.length() > 1024 || path.startsWith("/") || path.startsWith("~") || path.matches("^[A-Za-z]:.*")
                || path.contains("\\") || path.contains("?") || path.contains("#") || path.contains("%")
                || path.contains("//")) {
            throw new InvalidFieldException("uri", invalid);
        }
        for (int i = 0; i < path.length(); i++) {
            if (Character.isISOControl(path.charAt(i))) {
                throw new InvalidFieldException("uri", invalid);
            }
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new InvalidFieldException("uri", invalid);
            }
        }
        return path;
    }

    private static void requireNonBlankUri(String uri) {
        if (uri == null || uri.isBlank()) {
            throw new InvalidFieldException("uri", "uri is required — a git file path or a URL depending on sourceType");
        }
    }

    private KnowledgeBaseEntity requireKb(UUID kbId) {
        return knowledgeBaseRepository.findById(kbId)
                .orElseThrow(() -> new IllegalArgumentException("Knowledge base not found: " + kbId));
    }

    private KbSourceEntity requireSource(UUID kbId, UUID sourceId) {
        KbSourceEntity source = kbSourceRepository.findById(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("Source not found: " + sourceId));
        if (!source.getKnowledgeBaseId().equals(kbId)) {
            throw new IllegalArgumentException("Source " + sourceId + " does not belong to knowledge base " + kbId);
        }
        return source;
    }

    private KbSourceView toView(KbSourceEntity source) {
        List<KbDocumentEntity> documents = kbDocumentRepository.findByKbSourceId(source.getId());
        int ready = 0;
        int pending = 0;
        int failed = 0;
        for (KbDocumentEntity document : documents) {
            switch (document.getStatus()) {
                case "READY" -> ready++;
                case "PENDING" -> pending++;
                case "FAILED" -> failed++;
                default -> { /* e.g. EMBEDDING */ }
            }
        }
        return new KbSourceView(source.getId(), source.getSourceType(), source.getUri(), documents.size(), ready, pending, failed);
    }

    private JsonNode toAfterJson(KbSourceEntity source) {
        return objectMapper.valueToTree(
                Map.of("sourceType", String.valueOf(source.getSourceType()), "uri", String.valueOf(source.getUri())));
    }

    /** {@code audit_log.organization_id} is NOT NULL; resolves org/project from the KB's environment. */
    private void audit(KnowledgeBaseEntity kb, String action, UUID sourceId,
                        JsonNode before, JsonNode after, String actorPrincipalId) {
        UUID orgId = null;
        UUID projectId = null;
        EnvironmentEntity environment = environmentRepository.findById(kb.getEnvironmentId()).orElse(null);
        if (environment != null) {
            ProjectEntity project = projectRepository.findById(environment.getProjectId()).orElse(null);
            if (project != null) {
                orgId = project.getOrganizationId();
                projectId = project.getId();
            }
        }
        auditService.record(ActorType.USER, actorPrincipalId, action, "knowledgeBaseSource", sourceId,
                before, after, null, null, orgId, projectId, kb.getEnvironmentId());
    }
}
