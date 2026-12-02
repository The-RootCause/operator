package com.platform.api.socket;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code platform.runtime.socket.*}: the V4 Socket.IO listener ({@link RuntimeSocketServer}). Whether
 * it starts at all is {@code platform.runtime.socket.enabled} / {@code PLATFORM_RUNTIME_SOCKET_ENABLED}
 * (an {@code @ConditionalOnProperty} on the server, default on).
 *
 * @param host               {@code host} / {@code PLATFORM_RUNTIME_SOCKET_HOST}
 * @param port               {@code port} / {@code PLATFORM_RUNTIME_SOCKET_PORT} ({@code 0} = ephemeral, used by tests)
 * @param path               {@code path}
 * @param allowedOrigin      {@code allowed-origin} / {@code PLATFORM_RUNTIME_SOCKET_ALLOWED_ORIGIN}: CORS for the
 *                           polling transport; blank = echo the caller's Origin
 * @param maxMessageBytes    {@code max-message-bytes} / {@code PLATFORM_RUNTIME_SOCKET_MAX_MESSAGE_BYTES}
 * @param rateLimitPerSecond {@code rate-limit-per-second} / {@code PLATFORM_RUNTIME_SOCKET_RATE_LIMIT}:
 *                           {@code action.send} token bucket per socket
 * @param idleTimeout        {@code idle-timeout} / {@code PLATFORM_RUNTIME_SOCKET_IDLE_TIMEOUT}
 * @param startTimeout       {@code start-timeout} / {@code PLATFORM_RUNTIME_SOCKET_START_TIMEOUT}
 * @param shutdownGrace      {@code shutdown-grace}: how long stop() lets in-flight emits drain
 */
@Validated
@ConfigurationProperties(prefix = "platform.runtime.socket")
public record RuntimeSocketProperties(
        @DefaultValue("0.0.0.0") String host,
        @Min(0) @Max(65535) @DefaultValue("28082") int port,
        @DefaultValue("/v4/interact/socket") String path,
        String allowedOrigin,
        @DefaultValue("65536") int maxMessageBytes,
        @DefaultValue("5") double rateLimitPerSecond,
        @DefaultValue("PT30M") Duration idleTimeout,
        @DefaultValue("PT30S") Duration startTimeout,
        @NotNull @DefaultValue("PT0.3S") Duration shutdownGrace) {

    public RuntimeSocketProperties {
        allowedOrigin = allowedOrigin == null ? "" : allowedOrigin;
    }
}
