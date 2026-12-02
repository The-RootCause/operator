package com.platform.application.runtime;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Opaque V4 session keys: {@code vf_sess_} + 32 {@link SecureRandom} bytes in base62 (43 chars,
 * 256 bits). Only the SHA-256 hex digest is persisted; {@link #KEY_PREFIX_LENGTH} leading chars are
 * kept for display/audit.
 */
public final class RuntimeSessionKeys {

    public static final String PREFIX = "vf_sess_";
    public static final int RANDOM_BYTES = 32;
    /** base62 length of a 256-bit value. */
    public static final int ENCODED_LENGTH = 43;
    public static final int KEY_PREFIX_LENGTH = PREFIX.length() + 4;

    private static final char[] ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private RuntimeSessionKeys() {
    }

    public static String newKey() {
        return PREFIX + randomBase62(RANDOM_BYTES, ENCODED_LENGTH);
    }

    /** {@code bytes} random bytes in base62, left-padded with '0' to {@code length}. */
    public static String randomBase62(int bytes, int length) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return base62(buffer, length);
    }

    static String base62(byte[] value, int length) {
        BigInteger n = new BigInteger(1, value);
        BigInteger base = BigInteger.valueOf(62);
        StringBuilder sb = new StringBuilder();
        while (n.signum() > 0) {
            BigInteger[] qr = n.divideAndRemainder(base);
            sb.append(ALPHABET[qr[1].intValue()]);
            n = qr[0];
        }
        while (sb.length() < length) {
            sb.append('0');
        }
        return sb.reverse().toString();
    }

    /** Syntactically a session key ({@code vf_sess_} + 43 base62 chars). */
    public static boolean isWellFormed(String key) {
        if (key == null || !key.startsWith(PREFIX) || key.length() != PREFIX.length() + ENCODED_LENGTH) {
            return false;
        }
        for (int i = PREFIX.length(); i < key.length(); i++) {
            char c = key.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) {
                return false;
            }
        }
        return true;
    }

    public static String prefixOf(String key) {
        return key.substring(0, Math.min(key.length(), KEY_PREFIX_LENGTH));
    }

    public static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
