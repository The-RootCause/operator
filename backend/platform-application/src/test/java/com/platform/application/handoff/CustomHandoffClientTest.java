package com.platform.application.handoff;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.config.HandoffProperties;
import com.platform.application.handoff.CustomHandoffClient.HandoffCallException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Retries, idempotency header, timeouts and the SSRF policy of the outbound handoff client. */
class CustomHandoffClientTest {

    HttpServer server;
    final AtomicInteger failuresLeft = new AtomicInteger();
    final AtomicInteger statusOnFailure = new AtomicInteger(503);
    final AtomicInteger slowLeft = new AtomicInteger();
    final List<String> keys = new CopyOnWriteArrayList<>();
    final List<String> auth = new CopyOnWriteArrayList<>();
    final List<Duration> sleeps = new CopyOnWriteArrayList<>();
    String baseUrl;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/conversations", ex -> {
            keys.add(ex.getRequestHeaders().getFirst(CustomHandoffClient.IDEMPOTENCY_HEADER));
            auth.add(ex.getRequestHeaders().getFirst("Authorization"));
            ex.getRequestBody().readAllBytes();
            if (slowLeft.getAndDecrement() > 0) {
                try {
                    Thread.sleep(700);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            int status = failuresLeft.getAndDecrement() > 0 ? statusOnFailure.get() : 200;
            byte[] body = (status == 200 ? "{\"conversationId\":\"ext-1\",\"message\":\"hi\"}"
                    : "{\"error\":{\"code\":\"unavailable\"}}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    CustomHandoffClient client(boolean allowPrivate, Duration timeout) {
        return new CustomHandoffClient(new HandoffUrlPolicy(allowPrivate, InetAddress::getAllByName), new ObjectMapper(),
                new HandoffProperties(allowPrivate, timeout, 3, Duration.ofMillis(100), 20), sleeps::add);
    }

    @Test
    void retriesTransientFailures_withTheSameIdempotencyKey_andExponentialBackoff() {
        failuresLeft.set(2);
        var result = client(true, Duration.ofSeconds(5)).post(baseUrl, "/conversations", "tok", "key-1", Map.of("a", 1));
        assertThat(result.status()).isEqualTo(200);
        assertThat(result.attempts()).isEqualTo(3);
        assertThat(result.body().get("conversationId").asText()).isEqualTo("ext-1");
        assertThat(keys).containsExactly("key-1", "key-1", "key-1");
        assertThat(auth).containsOnly("Bearer tok");
        assertThat(sleeps).containsExactly(Duration.ofMillis(100), Duration.ofMillis(200));
    }

    @Test
    void gives_up_after_three_retries() {
        failuresLeft.set(10);
        assertThatThrownBy(() -> client(true, Duration.ofSeconds(5)).post(baseUrl, "/conversations", null, "k", Map.of()))
                .isInstanceOf(HandoffCallException.class)
                .satisfies(e -> {
                    assertThat(((HandoffCallException) e).attempts()).isEqualTo(4);
                    assertThat(((HandoffCallException) e).status()).isEqualTo(503);
                });
        assertThat(keys).hasSize(4);
        assertThat(auth).containsOnlyNulls();
    }

    @Test
    void doesNotRetryOtherClientErrors_but_retries429() {
        failuresLeft.set(1);
        statusOnFailure.set(400);
        assertThatThrownBy(() -> client(true, Duration.ofSeconds(5)).post(baseUrl, "/conversations", "t", "k", Map.of()))
                .isInstanceOf(HandoffCallException.class)
                .hasMessageContaining("HTTP 400 (unavailable)");
        assertThat(keys).hasSize(1);

        keys.clear();
        failuresLeft.set(1);
        statusOnFailure.set(429);
        assertThat(client(true, Duration.ofSeconds(5)).post(baseUrl, "/conversations", "t", "k", Map.of()).attempts()).isEqualTo(2);
    }

    @Test
    void retriesTimeouts() {
        slowLeft.set(1);
        var result = client(true, Duration.ofMillis(300)).post(baseUrl, "/conversations", "t", "k", Map.of());
        assertThat(result.attempts()).isEqualTo(2);
    }

    @Test
    void privateTargetsNeedTheOptIn_andMetadataIsAlwaysBlocked() {
        assertThatThrownBy(() -> client(false, Duration.ofSeconds(5)).post(baseUrl, "/conversations", "t", "k", Map.of()))
                .isInstanceOf(HandoffCallException.class)
                .hasMessageContaining("refused");
        assertThat(keys).isEmpty();
        assertThatThrownBy(() -> client(true, Duration.ofSeconds(5))
                .post("http://169.254.169.254/latest", "/conversations", "t", "k", Map.of()))
                .isInstanceOf(HandoffCallException.class)
                .hasMessageContaining("refused");
    }
}
