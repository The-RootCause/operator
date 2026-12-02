package com.platform.application.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code platform.runtime.*}: the Voiceflow V4 session-first runtime. The Socket.IO listener
 * ({@code platform.runtime.socket.*}) is {@code platform-api}'s {@code RuntimeSocketProperties}. Two
 * keys stay annotation placeholders on {@code RuntimeSessionSweeper}:
 * {@code platform.runtime.session.sweep-interval} ({@code @Scheduled}, default {@code PT1M}) and
 * {@code platform.runtime.session.sweeper-enabled} ({@code @ConditionalOnProperty}, default on).
 *
 * @param session {@code session.*}
 * @param files   {@code files.*}
 */
@Validated
@ConfigurationProperties(prefix = "platform.runtime")
public record RuntimeProperties(@Valid @DefaultValue Session session, @Valid @DefaultValue Files files) {

    /**
     * @param ttl               {@code ttl} / {@code PLATFORM_RUNTIME_SESSION_TTL}: hard cap on a session's life
     * @param inactivityTimeout {@code inactivity-timeout} / {@code PLATFORM_RUNTIME_SESSION_INACTIVITY_TIMEOUT}:
     *                          sliding inactivity timeout
     */
    public record Session(@DefaultValue("PT24H") Duration ttl, @DefaultValue("PT30M") Duration inactivityTimeout) {
    }

    /**
     * @param dir               {@code dir} / {@code PLATFORM_RUNTIME_UPLOADS_DIR}: attachment upload root
     * @param maxBytes          {@code max-bytes} / {@code PLATFORM_RUNTIME_FILE_MAX_BYTES}: per-file size cap
     * @param maxPerTurn        {@code max-per-turn} / {@code PLATFORM_RUNTIME_FILE_MAX_PER_TURN}
     * @param ttl               {@code ttl} / {@code PLATFORM_RUNTIME_FILE_TTL}: how long a file outlives its session
     * @param allowPrivateUrls  {@code allow-private-urls} / {@code PLATFORM_RUNTIME_ALLOW_PRIVATE_FILE_URLS}
     * @param maxExtractedChars {@code max-extracted-chars} / {@code PLATFORM_RUNTIME_FILE_MAX_EXTRACTED_CHARS}
     */
    public record Files(
            @NotNull @DefaultValue("./data/runtime-uploads") String dir,
            @DefaultValue("20971520") long maxBytes,
            @DefaultValue("10") int maxPerTurn,
            @DefaultValue("PT24H") Duration ttl,
            @DefaultValue("false") boolean allowPrivateUrls,
            @DefaultValue("50000") int maxExtractedChars) {
    }
}
