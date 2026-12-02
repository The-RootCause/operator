package com.platform.application.knowledge;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * One {@code kb_sources} row within a {@link KnowledgeBaseDetail}, annotated with the aggregate
 * ingestion status of its {@code kb_documents} children. {@code documentCount} is the total
 * regardless of status (so it can exceed {@code readyCount + pendingCount + failedCount} while a
 * document sits in an intermediate state such as {@code EMBEDDING}).
 *
 * <p>{@code displayName} is the name to show for the source: an uploaded file's name as uploaded
 * (its stored name without the {@code <uuid>-} prefix {@link KbUploadStorageService} adds to keep
 * stored names unique), a git file's base name, or a URL as is. The stored name stays internal (it
 * is in {@code uri} and kb.yaml).
 */
public record KbSourceView(
        UUID id,
        String sourceType,
        String uri,
        String displayName,
        int documentCount,
        int readyCount,
        int pendingCount,
        int failedCount) {

    private static final Pattern STORED_UPLOAD_PREFIX =
            Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}-(?=.)");

    public KbSourceView(UUID id, String sourceType, String uri, int documentCount, int readyCount, int pendingCount,
                        int failedCount) {
        this(id, sourceType, uri, displayNameOf(sourceType, uri), documentCount, readyCount, pendingCount, failedCount);
    }

    /** See the class javadoc. */
    static String displayNameOf(String sourceType, String uri) {
        if (uri == null || uri.isBlank() || "URL".equals(sourceType)) {
            return uri;
        }
        String base = uri;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0 && slash < base.length() - 1) {
            base = base.substring(slash + 1);
        }
        return "UPLOADED_OBJECT".equals(sourceType) ? STORED_UPLOAD_PREFIX.matcher(base).replaceFirst("") : base;
    }
}
