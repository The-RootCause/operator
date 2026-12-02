package com.platform.sync.parsing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Computes a git blob sha1 purely from file content — {@code sha1("blob " + byteLength + "\0" + bytes)} —
 * matching exactly what GitHub itself computes for the same bytes. {@link com.platform.sync.ConfigFileParser#parse}
 * only receives a file's path and content (no blob sha), so this lets
 * {@link YamlConfigFileParser} still populate every {@code ParsedEntity}'s required
 * {@code blobSha()} field without the caller needing to pass one in.
 */
public final class GitBlobShaCalculator {

    private GitBlobShaCalculator() {
    }

    public static String compute(String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            sha1.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.UTF_8));
            byte[] digest = sha1.digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // SHA-1 is a JDK-mandatory algorithm; this cannot happen on a conforming JVM.
            throw new IllegalStateException("SHA-1 MessageDigest unavailable", e);
        }
    }
}
