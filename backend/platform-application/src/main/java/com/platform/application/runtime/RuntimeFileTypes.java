package com.platform.application.runtime;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * MIME handling for V4 attachments: the upload allowlist, real-type content sniffing, and the
 * categories that decide how a file reaches the model (image → {@code ImageContent}, document →
 * extracted text, other → name and type only). {@code text/html}, SVG and XML are never accepted
 * or served inline (stored-XSS vectors on a public, unauthenticated URL).
 */
public final class RuntimeFileTypes {

    public static final Set<String> IMAGE_TYPES = Set.of("image/png", "image/jpeg", "image/webp", "image/gif");
    public static final Set<String> TEXT_LIKE_TYPES = Set.of(
            "text/plain", "text/csv", "text/markdown", "text/x-markdown", "application/json", "text/tab-separated-values");
    public static final String PDF = "application/pdf";
    /** What {@code POST /v4/interact/upload} accepts. */
    public static final Set<String> UPLOAD_ALLOWLIST;

    static {
        HashSet<String> all = new HashSet<>(IMAGE_TYPES);
        all.addAll(TEXT_LIKE_TYPES);
        all.add(PDF);
        UPLOAD_ALLOWLIST = Set.copyOf(all);
    }

    private RuntimeFileTypes() {
    }

    public enum Category { IMAGE, DOCUMENT, OTHER }

    /** Lower-cased base type without parameters ({@code "Text/Plain; charset=x"} → {@code "text/plain"}). */
    public static String baseType(String contentType) {
        if (contentType == null) {
            return null;
        }
        int semicolon = contentType.indexOf(';');
        String base = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType).trim().toLowerCase(Locale.ROOT);
        if ("image/jpg".equals(base)) {
            return "image/jpeg";
        }
        return base.isEmpty() ? null : base;
    }

    public static Category categoryOf(String mimeType) {
        String base = baseType(mimeType);
        if (base == null) {
            return Category.OTHER;
        }
        if (IMAGE_TYPES.contains(base)) {
            return Category.IMAGE;
        }
        if (PDF.equals(base) || isTextLike(base)) {
            return Category.DOCUMENT;
        }
        return Category.OTHER;
    }

    public static boolean isTextLike(String base) {
        return base != null && (TEXT_LIKE_TYPES.contains(base)
                || (base.startsWith("text/") && !"text/html".equals(base) && !"text/xml".equals(base)));
    }

    /** Never rendered inline by us, regardless of what was declared. */
    public static boolean isActiveContent(String base) {
        return base != null && (base.contains("html") || base.contains("svg") || base.contains("xml")
                || base.contains("javascript") || base.contains("ecmascript"));
    }

    /**
     * The real type of {@code bytes} by signature: an image/PDF magic number, {@code text} for
     * valid UTF-8 without NUL bytes that doesn't look like markup, else {@code null} (unknown /
     * binary / markup).
     */
    public static String sniff(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        if (startsWith(bytes, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        if (startsWith(bytes, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (startsWith(bytes, 'G', 'I', 'F', '8')) {
            return "image/gif";
        }
        if (bytes.length >= 12 && startsWith(bytes, 'R', 'I', 'F', 'F')
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return "image/webp";
        }
        if (startsWith(bytes, '%', 'P', 'D', 'F', '-')) {
            return PDF;
        }
        return looksLikePlainText(bytes) ? "text" : null;
    }

    /**
     * Whether sniffed content agrees with a declared base type: images/PDF must match exactly;
     * a text-like declaration needs sniffed {@code text}.
     */
    public static boolean sniffMatches(String declaredBase, String sniffed) {
        if (declaredBase == null || sniffed == null) {
            return false;
        }
        if ("text".equals(sniffed)) {
            return isTextLike(declaredBase);
        }
        return sniffed.equals(declaredBase);
    }

    static boolean looksLikePlainText(byte[] bytes) {
        int limit = Math.min(bytes.length, 64 * 1024);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) {
                return false;
            }
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, bytes.length));
        } catch (CharacterCodingException e) {
            return false;
        }
        String head = new String(bytes, 0, Math.min(bytes.length, 512), StandardCharsets.UTF_8)
                .stripLeading().toLowerCase(Locale.ROOT);
        return !(head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("<svg")
                || head.startsWith("<?xml") || head.startsWith("<script") || head.startsWith("<head")
                || head.startsWith("<body") || head.startsWith("<iframe"));
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /** A filesystem- and URL-safe file name: {@code [A-Za-z0-9._-]}, no leading dots, ≤ 100 chars. */
    public static String sanitizeFilename(String name) {
        String base = name == null ? "" : name;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (char c : base.toCharArray()) {
            sb.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '-' || c == '_' ? c : '_');
        }
        String cleaned = sb.toString().replaceAll("_{2,}", "_");
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.length() > 100) {
            int dot = cleaned.lastIndexOf('.');
            String ext = dot > 0 && cleaned.length() - dot <= 10 ? cleaned.substring(dot) : "";
            cleaned = cleaned.substring(0, 100 - ext.length()) + ext;
        }
        return cleaned.isBlank() || cleaned.equals("_") ? "file" : cleaned;
    }
}
