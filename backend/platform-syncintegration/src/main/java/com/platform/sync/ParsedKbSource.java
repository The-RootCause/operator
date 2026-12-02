package com.platform.sync;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One entry of a {@code kb.yaml} {@code sources:} list:
 * <pre>
 * - type: url        # url | git_file | upload
 *   uri: https://...  # url / git_file: the URL or repository path
 * - type: upload
 *   name: 3f2a-handbook.pdf   # upload: the stored file name (never an absolute path)
 *   sha256: ...               # optional
 * </pre>
 *
 * @param type   {@code url}, {@code git_file} or {@code upload} (lower case)
 * @param ref    the URI (url/git_file) or stored file name (upload)
 * @param sha256 content checksum when known, else null
 */
public record ParsedKbSource(String type, String ref, String sha256) {

    public static final String URL = "url";
    public static final String GIT_FILE = "git_file";
    public static final String UPLOAD = "upload";

    /** Database {@code kb_sources.source_type} → YAML type. */
    public static String typeOf(String sourceType) {
        if (sourceType == null) {
            return null;
        }
        return switch (sourceType.toUpperCase(Locale.ROOT)) {
            case "URL" -> URL;
            case "GIT_FILE" -> GIT_FILE;
            case "UPLOADED_OBJECT" -> UPLOAD;
            default -> sourceType.toLowerCase(Locale.ROOT);
        };
    }

    /** YAML type → database {@code kb_sources.source_type}; null for an unknown type. */
    public static String sourceTypeOf(String type) {
        if (type == null) {
            return null;
        }
        return switch (type.trim().toLowerCase(Locale.ROOT)) {
            case URL -> "URL";
            case GIT_FILE, "git-file", "gitfile" -> "GIT_FILE";
            case UPLOAD, "uploaded_object" -> "UPLOADED_OBJECT";
            default -> null;
        };
    }

    /** The canonical YAML map ({@code type}, then {@code uri} or {@code name}, then {@code sha256} when set). */
    public Map<String, Object> toYaml() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put(UPLOAD.equals(type) ? "name" : "uri", ref);
        if (sha256 != null && !sha256.isBlank()) {
            m.put("sha256", sha256);
        }
        return m;
    }

    /** Reads one structured entry; null when it has no usable type/ref. */
    public static ParsedKbSource fromYaml(Map<?, ?> entry) {
        Object rawType = entry.get("type");
        String type = rawType == null ? null : typeOf(sourceTypeOf(String.valueOf(rawType)));
        Object rawRef = entry.containsKey("uri") ? entry.get("uri") : entry.get("name");
        if (type == null || rawRef == null || String.valueOf(rawRef).isBlank()) {
            return null;
        }
        Object sha = entry.get("sha256");
        return new ParsedKbSource(type, String.valueOf(rawRef), sha == null ? null : String.valueOf(sha));
    }
}
