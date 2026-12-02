package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code platform.auth.*}: login lockout ({@code LoginAttemptService}).
 *
 * @param lockout {@code platform.auth.lockout.*}
 */
@Validated
@ConfigurationProperties(prefix = "platform.auth")
public record AuthProperties(@DefaultValue Lockout lockout) {

    /**
     * @param maxFailures {@code max-failures} / {@code PLATFORM_LOGIN_MAX_FAILURES}: consecutive bad
     *                    passwords before a login key is locked
     * @param duration    {@code duration} / {@code PLATFORM_LOGIN_LOCK_DURATION}: how long it stays locked
     */
    public record Lockout(@DefaultValue("5") int maxFailures, @DefaultValue("PT15M") Duration duration) {
    }
}
