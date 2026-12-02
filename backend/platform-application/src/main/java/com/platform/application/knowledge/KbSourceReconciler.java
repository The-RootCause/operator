package com.platform.application.knowledge;


import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.sync.ParsedKbSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * kb.yaml {@code sources:} ⇄ {@code kb_sources} rows. Both directions key a source by its
 * environment-independent identity ({@link KbSourceKeys#sourceKey}: type + URI, or the
 * stored file name for an upload), the same identity the gitless fork/merge engine uses.
 *
 * <p>Reconciling (a git sync): rows the file no longer lists are removed (their vectors too),
 * new URL / repository-file sources are added (validated exactly like the API validates them),
 * checksums are updated. An upload is only a name (+ the sha256 of its bytes) in git — its bytes
 * live in the platform's upload store — so a listed upload is added when that file exists in the
 * knowledge base's own upload directory or can be restored from the project's content-addressed
 * blob ({@link KbUploadStorageService#restoreFromBlob}); otherwise it is reported and skipped. Any change marks the KB
 * {@code needsReindex}.
 */
@Service
public class KbSourceReconciler {

    private final KbSourceRepository kbSourceRepository;
    private final KbUploadStorageService uploadStorage;
    private final KnowledgeSourceUrlPolicy urlPolicy;
    /** Optional: drops a removed source's vectors. */
    private final ObjectProvider<KnowledgeVectorCleanupService> vectorCleanup;

    public KbSourceReconciler(KbSourceRepository kbSourceRepository, KbUploadStorageService uploadStorage,
                              KnowledgeSourceUrlPolicy urlPolicy,
                              ObjectProvider<KnowledgeVectorCleanupService> vectorCleanup) {
        this.kbSourceRepository = kbSourceRepository;
        this.uploadStorage = uploadStorage;
        this.urlPolicy = urlPolicy;
        this.vectorCleanup = vectorCleanup;
    }

    /** The KB's stored sources in kb.yaml form, sorted by (type, ref). */
    public List<ParsedKbSource> read(UUID knowledgeBaseId) {
        if (knowledgeBaseId == null) {
            return List.of();
        }
        return sorted(kbSourceRepository.findByKnowledgeBaseId(knowledgeBaseId).stream()
                .map(KbSourceReconciler::toParsed)
                .toList());
    }

    /** kb.yaml order: by (type, ref), one entry per identity (the first wins), so writes are stable. */
    public static List<ParsedKbSource> sorted(List<ParsedKbSource> sources) {
        if (sources == null) {
            return List.of();
        }
        Map<String, ParsedKbSource> unique = new LinkedHashMap<>();
        for (ParsedKbSource source : sources) {
            unique.putIfAbsent(source.type() + ":" + source.ref(), source);
        }
        return unique.values().stream()
                .sorted(Comparator.comparing(ParsedKbSource::type).thenComparing(ParsedKbSource::ref))
                .toList();
    }

    public static ParsedKbSource toParsed(KbSourceEntity source) {
        return new ParsedKbSource(ParsedKbSource.typeOf(source.getSourceType()),
                KbSourceKeys.sourceRef(source.getSourceType(), source.getUri()), source.getChecksum());
    }

    /**
     * Makes {@code kb}'s rows match {@code desired}. {@code kb} must be saved (have an id); the
     * caller saves it afterwards ({@code needsReindex} may be set here).
     *
     * @return descriptions of listed sources that were skipped
     */
    public List<String> reconcile(KnowledgeBaseEntity kb, List<ParsedKbSource> desired) {
        List<String> skipped = new ArrayList<>();
        Map<String, KbSourceEntity> existing = new LinkedHashMap<>();
        for (KbSourceEntity row : kbSourceRepository.findByKnowledgeBaseId(kb.getId())) {
            existing.put(KbSourceKeys.sourceKey(row.getSourceType(), row.getUri()), row);
        }
        boolean changed = false;
        Map<String, ParsedKbSource> wanted = new LinkedHashMap<>();
        for (ParsedKbSource source : desired) {
            String sourceType = ParsedKbSource.sourceTypeOf(source.type());
            if (sourceType == null) {
                skipped.add("source of unknown type '" + source.type() + "'");
                continue;
            }
            wanted.put(sourceType + ":" + source.ref(), source);
        }
        for (Map.Entry<String, KbSourceEntity> row : existing.entrySet()) {
            if (!wanted.containsKey(row.getKey())) {
                kbSourceRepository.delete(row.getValue());
                KnowledgeVectorCleanupService cleanup = vectorCleanup.getIfAvailable();
                if (cleanup != null) {
                    cleanup.sourceDeleted(kb, row.getValue().getId());
                }
                changed = true;
            }
        }
        for (Map.Entry<String, ParsedKbSource> entry : wanted.entrySet()) {
            ParsedKbSource source = entry.getValue();
            KbSourceEntity row = existing.get(entry.getKey());
            if (row != null) {
                if (source.sha256() != null && !Objects.equals(row.getChecksum(), source.sha256())) {
                    row.setChecksum(source.sha256());
                    kbSourceRepository.save(row);
                    changed = true;
                }
                continue;
            }
            String sourceType = ParsedKbSource.sourceTypeOf(source.type());
            String uri;
            try {
                uri = storedUri(kb.getId(), sourceType, source.ref(), source.sha256());
            } catch (RuntimeException e) {
                skipped.add(source.type() + " '" + source.ref() + "' (" + e.getMessage() + ")");
                continue;
            }
            if (uri == null) {
                skipped.add("upload '" + source.ref() + "' (file not in this knowledge base's upload store)");
                continue;
            }
            kbSourceRepository.save(KbSourceEntity.builder()
                    .knowledgeBaseId(kb.getId())
                    .sourceType(sourceType)
                    .uri(uri)
                    .checksum(source.sha256())
                    .build());
            changed = true;
        }
        if (changed) {
            kb.setNeedsReindex(true);
        }
        return skipped;
    }

    /**
     * The {@code kb_sources.uri} for a listed source; null for an upload whose file is neither in
     * the KB's directory nor restorable from the project's blob {@code sha256}.
     */
    private String storedUri(UUID kbId, String sourceType, String ref, String sha256) {
        return switch (sourceType) {
            case "URL" -> urlPolicy.validateForSave(ref);
            case "GIT_FILE" -> KbSourceService.requireRepoRelativePath(ref);
            case "UPLOADED_OBJECT" -> {
                if (ref.contains("/") || ref.contains("\\") || ref.equals("..") || ref.equals(".")) {
                    throw new IllegalArgumentException("an upload is named by its stored file name only");
                }
                Path dir = uploadStorage.uploadsRoot().resolve(kbId.toString()).normalize();
                Path file = dir.resolve(ref).normalize();
                if (!file.startsWith(dir)) {
                    yield null;
                }
                yield Files.isRegularFile(file) ? file.toString() : uploadStorage.restoreFromBlob(kbId, ref, sha256).orElse(null);
            }
            default -> throw new IllegalArgumentException("unsupported source type");
        };
    }
}
