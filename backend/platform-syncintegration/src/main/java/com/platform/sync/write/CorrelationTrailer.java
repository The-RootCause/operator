package com.platform.sync.write;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads/writes the {@code Correlation-Id: <uuid>} git-trailer this platform embeds in commit
 * messages it writes itself, so a later webhook-observed push can be joined back to the
 * {@code USER}-actor audit row written at propose time (see {@link com.platform.sync.ChangeOrigin}).
 */
public final class CorrelationTrailer {

    private static final String KEY = "Correlation-Id";
    private static final Pattern TRAILER_PATTERN =
            Pattern.compile("(?m)^Correlation-Id:\\s*([0-9a-fA-F-]{36})\\s*$");

    private CorrelationTrailer() {
    }

    /** Appends the trailer as its own paragraph at the end of {@code message}. */
    public static String append(String message, UUID correlationId) {
        String base = message == null ? "" : message.stripTrailing();
        return base + "\n\n" + KEY + ": " + correlationId;
    }

    /** Parses the trailer out of a commit message, if present. Takes the last match if repeated. */
    public static Optional<UUID> parse(String commitMessage) {
        if (commitMessage == null) {
            return Optional.empty();
        }
        Matcher matcher = TRAILER_PATTERN.matcher(commitMessage);
        UUID found = null;
        while (matcher.find()) {
            found = UUID.fromString(matcher.group(1));
        }
        return Optional.ofNullable(found);
    }
}
