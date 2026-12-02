package com.platform.application.knowledge;

import java.util.Locale;
import java.util.Set;

/**
 * The file extensions {@code UPLOADED_OBJECT}-kind knowledge base sources accept — shared between
 * {@link KbUploadStorageService} (upload-time validation) and {@link KnowledgeIngestionService}
 * (extraction-time dispatch) so the two can never drift out of sync on what's actually supported.
 * Deliberately a small, explicit allowlist rather than "whatever a library happens to parse" — see
 * the product task's own "accept .pdf/.txt/.md at minimum, reject other types with a clear error"
 * scope decision.
 */
final class KbUploadedFileTypes {

    static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "txt", "md");

    /** Lower-cased extension with no leading dot, or {@code ""} if {@code filename} has none. */
    static String extensionOf(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private KbUploadedFileTypes() {
    }
}
