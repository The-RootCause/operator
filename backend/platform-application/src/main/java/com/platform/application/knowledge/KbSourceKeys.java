package com.platform.application.knowledge;

import java.nio.file.Path;

/**
 * The environment-independent identity of a knowledge-base source: {@code <sourceType>:<ref>}, where
 * an uploaded file's ref is its stored file NAME, not the absolute path (the path embeds the owning
 * knowledge base id — see {@link KbUploadStorageService} — while the same file copied into another
 * environment's knowledge base keeps its name).
 */
public final class KbSourceKeys {

    public static final String UPLOADED_OBJECT = "UPLOADED_OBJECT";

    private KbSourceKeys() {
    }

    public static String sourceKey(String sourceType, String uri) {
        return sourceType + ":" + sourceRef(sourceType, uri);
    }

    public static String sourceRef(String sourceType, String uri) {
        if (UPLOADED_OBJECT.equals(sourceType) && uri != null && !uri.isBlank()) {
            Path fileName = Path.of(uri).getFileName();
            return fileName == null ? uri : fileName.toString();
        }
        return uri;
    }
}
