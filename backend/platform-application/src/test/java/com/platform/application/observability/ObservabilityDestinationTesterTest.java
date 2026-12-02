package com.platform.application.observability;

import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.outbound.OutboundUrlPolicy.BlockedOutboundTargetException;
import com.platform.langchain4j.observability.export.ObservabilityDestination;
import com.platform.langchain4j.observability.export.ObservabilityPreset;
import com.platform.langchain4j.observability.export.OtlpProtocol;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ObservabilityDestinationTesterTest {

    static final String SECRET = "sk-very-secret-value";
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/traces", ex -> respond(ex, 200, ""));
        server.createContext("/denied/v1/traces", ex -> respond(ex, 401,
                "{\"error\":\"bad key " + ex.getRequestHeaders().getFirst("Authorization") + "\"}"));
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, int status, String body) throws IOException {
        ex.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
        ex.close();
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static ObservabilityDestination dest(String preset, String endpoint, Map<String, String> headers) {
        return new ObservabilityDestination(UUID.randomUUID(), UUID.randomUUID(), "d", preset, endpoint,
                OtlpProtocol.HTTP_PROTOBUF, headers, true, Map.of());
    }

    private static ObservabilityDestinationTester tester(boolean allowPrivate, ObservabilityDestinationService service, TestRunRegistry runs) {
        return new ObservabilityDestinationTester(service, mock(ProjectObservabilityPortImpl.class),
                ObservabilityTestSupport.policy(allowPrivate), runs, "svc", Duration.ofSeconds(2));
    }

    @Test
    void classify_statusesAndExceptions() {
        assertThat(ObservabilityDestinationTester.classify(200, null)).isEqualTo("ok");
        assertThat(ObservabilityDestinationTester.classify(204, null)).isEqualTo("ok");
        assertThat(ObservabilityDestinationTester.classify(401, null)).isEqualTo("unauthorized");
        assertThat(ObservabilityDestinationTester.classify(403, null)).isEqualTo("forbidden");
        assertThat(ObservabilityDestinationTester.classify(404, null)).isEqualTo("not_found");
        assertThat(ObservabilityDestinationTester.classify(500, null)).isEqualTo("http_error");
        assertThat(ObservabilityDestinationTester.classify(302, null)).isEqualTo("http_error");
        assertThat(ObservabilityDestinationTester.classify(null, new ConnectException("refused"))).isEqualTo("connection_refused");
        assertThat(ObservabilityDestinationTester.classify(null, new SSLHandshakeException("pkix"))).isEqualTo("tls");
        assertThat(ObservabilityDestinationTester.classify(null, new SocketTimeoutException())).isEqualTo("timeout");
        assertThat(ObservabilityDestinationTester.classify(null, new UnknownHostException("x"))).isEqualTo("dns");
        assertThat(ObservabilityDestinationTester.classify(null, new BlockedOutboundTargetException("no"))).isEqualTo("blocked");
        assertThat(ObservabilityDestinationTester.classify(null, new IllegalStateException("x"))).isEqualTo("error");
        // Wrapped causes (e.g. the gRPC exporter's failure) are unwrapped.
        assertThat(ObservabilityDestinationTester.classify(null, new RuntimeException(new ConnectException("refused"))))
                .isEqualTo("connection_refused");
        assertThat(ObservabilityDestinationTester.classify(null, new IOException(new SSLHandshakeException("x")))).isEqualTo("tls");
    }

    @Test
    void hints_arePresetAwareAndMentionTheFixes() {
        Duration t = Duration.ofSeconds(10);
        assertThat(ObservabilityDestinationTester.hint("unauthorized", "langfuse", 401, t)).contains("public/secret key pair", "region");
        assertThat(ObservabilityDestinationTester.hint("unauthorized", "braintrust", 401, t)).contains("API key");
        assertThat(ObservabilityDestinationTester.hint("not_found", "otlp", 404, t)).contains("/v1/traces");
        assertThat(ObservabilityDestinationTester.hint("connection_refused", "otlp", null, t)).contains("backend container");
        assertThat(ObservabilityDestinationTester.hint("tls", "otlp", null, t)).contains("http://");
        assertThat(ObservabilityDestinationTester.hint("blocked", "otlp", null, t)).contains("PLATFORM_OBSERVABILITY_ALLOW_PRIVATE_TARGETS");
        for (String kind : List.of("ok", "forbidden", "timeout", "dns", "http_error", "error")) {
            assertThat(ObservabilityDestinationTester.hint(kind, "otlp", 500, t)).isNotBlank();
        }
    }

    @Test
    void lookIn_perPreset() {
        assertThat(ObservabilityDestinationTester.lookIn("braintrust", Map.of("parent", "support-bot"), Map.of(),
                "https://api.braintrust.dev/otel/v1/traces", "svc"))
                .isEqualTo(new ObservabilityDestinationTester.LookIn("Open Braintrust → project support-bot → Logs", "https://www.braintrust.dev/app"));
        assertThat(ObservabilityDestinationTester.lookIn("phoenix", Map.of(), Map.of("openinference.project.name", "bot"),
                "http://phoenix:6006/v1/traces", "svc"))
                .isEqualTo(new ObservabilityDestinationTester.LookIn("Open Phoenix → project bot → Traces", "http://phoenix:6006"));
        assertThat(ObservabilityDestinationTester.lookIn("arize", Map.of(), Map.of("openinference.project.name", "bot"),
                "https://otlp.arize.com/v1/traces", "svc").url()).isEqualTo("https://app.arize.com");
        assertThat(ObservabilityDestinationTester.lookIn("langfuse", Map.of(), Map.of(),
                "https://us.cloud.langfuse.com/api/public/otel/v1/traces", "svc"))
                .isEqualTo(new ObservabilityDestinationTester.LookIn("Open Langfuse → your project → Tracing", "https://us.cloud.langfuse.com"));
        assertThat(ObservabilityDestinationTester.lookIn("honeycomb", Map.of(), Map.of(), "https://api.eu1.honeycomb.io/v1/traces", "svc"))
                .isEqualTo(new ObservabilityDestinationTester.LookIn("Open Honeycomb → dataset svc → Query", "https://ui.eu1.honeycomb.io"));
        assertThat(ObservabilityDestinationTester.lookIn("honeycomb", Map.of("dataset", "ds"), Map.of(), "https://api.honeycomb.io/v1/traces", "svc"))
                .isEqualTo(new ObservabilityDestinationTester.LookIn("Open Honeycomb → dataset ds → Query", "https://ui.honeycomb.io"));
        assertThat(ObservabilityDestinationTester.lookIn("datadog", Map.of(), Map.of(), "http://localhost:4318/v1/traces", "svc"))
                .isEqualTo(new ObservabilityDestinationTester.LookIn("Open Datadog → LLM Observability → Traces", null));
        assertThat(ObservabilityDestinationTester.lookIn("datadog", Map.of("product", "apm"), Map.of(), "https://otlp.us5.datadoghq.com/v1/traces", "svc"))
                .isEqualTo(new ObservabilityDestinationTester.LookIn("Open Datadog → APM → Traces", "https://us5.datadoghq.com"));
        assertThat(ObservabilityDestinationTester.datadogSite("https://otlp.datadoghq.eu/v1/traces")).isEqualTo("https://app.datadoghq.eu");
        assertThat(ObservabilityDestinationTester.lookIn("otlp", Map.of(), Map.of(), "http://c/v1/traces", "svc"))
                .isEqualTo(new ObservabilityDestinationTester.LookIn("Look for a span named platform.test_span from service svc", null));
    }

    @Test
    void printable_dropsBinary_collapsesWhitespace_caps() {
        assertThat(ObservabilityDestinationTester.printable("")).isEmpty();
        assertThat(ObservabilityDestinationTester.printable("\u0000\u0001binary")).isEmpty();
        assertThat(ObservabilityDestinationTester.printable("{\n  \"error\": \"bad key\"\n}")).isEqualTo("{ \"error\": \"bad key\" }");
        assertThat(ObservabilityDestinationTester.printable("x".repeat(1000))).hasSize(ObservabilityDestinationTester.MAX_BODY_CHARS + 1);
    }

    @Test
    void redact_removesHeaderValuesAndTheirCredentialPart() {
        ObservabilityDestination d = dest("otlp", "https://x", Map.of("Authorization", "Bearer " + SECRET));
        assertThat(ObservabilityDestinationTester.redact("echo Bearer " + SECRET + " and " + SECRET, d))
                .doesNotContain(SECRET).contains("[redacted]");
    }

    @Test
    void send_blockedTargetIsReportedNotThrown() {
        ObservabilityDestinationTester.Outcome r = tester(false, mock(ObservabilityDestinationService.class), new TestRunRegistry())
                .send(dest("otlp", "http://localhost:4318/v1/traces", Map.of()));
        assertThat(r.ok()).isFalse();
        assertThat(r.httpStatus()).isNull();
        assertThat(r.kind()).isEqualTo("blocked");
        assertThat(r.message()).startsWith("Endpoint refused");
        assertThat(r.traceId()).hasSize(32);
    }

    @Test
    void send_connectionRefused() throws IOException {
        int port;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            port = s.getLocalPort();
        }
        ObservabilityDestinationTester.Outcome r = tester(true, mock(ObservabilityDestinationService.class), new TestRunRegistry())
                .send(dest("otlp", "http://127.0.0.1:" + port + "/v1/traces", Map.of()));
        assertThat(r.kind()).isEqualTo("connection_refused");
        assertThat(r.ok()).isFalse();
    }

    @Test
    void draftTest_okRecordsAPassingRun_401IsUnauthorizedWithoutEchoingTheSecret() {
        ObservabilityDestinationService service = mock(ObservabilityDestinationService.class);
        TestRunRegistry runs = new TestRunRegistry();
        UUID projectId = UUID.randomUUID();
        ObservabilityDestination ok = dest("braintrust", url("/v1/traces"), Map.of("Authorization", "Bearer " + SECRET));
        ObservabilityDestination denied = dest("langfuse", url("/denied/v1/traces"), Map.of("Authorization", "Bearer " + SECRET));
        ObservabilityDestinationService.Effective eff = new ObservabilityDestinationService.Effective(ObservabilityPreset.BRAINTRUST,
                ok.endpoint(), OtlpProtocol.HTTP_PROTOBUF, null, Map.of("parent", "support-bot"), ok.headers(), Map.of(), List.of());
        var okInput = new ObservabilityDestinationService.DestinationInput("a", "braintrust", null, null, null, null, null, null, null, null, null);
        var deniedInput = new ObservabilityDestinationService.DestinationInput("b", "langfuse", null, null, null, null, null, null, null, null, null);
        when(service.draft(eq(projectId), any(), eq(okInput))).thenReturn(new ObservabilityDestinationService.Draft(ok, eff, "hash-ok"));
        when(service.draft(eq(projectId), any(), eq(deniedInput))).thenReturn(new ObservabilityDestinationService.Draft(denied, eff, "hash-denied"));
        ObservabilityDestinationTester tester = tester(true, service, runs);

        ObservabilityDestinationTester.TestResponse r = tester.testDraft(projectId, null, okInput);
        assertThat(r.ok()).isTrue();
        assertThat(r.httpStatus()).isEqualTo(200);
        assertThat(r.message()).startsWith("HTTP 200");
        assertThat(r.testRunId()).isNotBlank();
        assertThat(r.details().kind()).isEqualTo("ok");
        assertThat(r.details().spanName()).isEqualTo("platform.test_span");
        assertThat(r.details().traceId()).matches("[0-9a-f]{32}");
        assertThat(r.details().protocol()).isEqualTo("http/protobuf");
        assertThat(r.details().endpoint()).isEqualTo(ok.endpoint());
        assertThat(r.details().lookIn().text()).isEqualTo("Open Braintrust → project support-bot → Logs");
        runs.requirePassing(projectId, ConnectionType.OBSERVABILITY_DESTINATION, r.testRunId(), "hash-ok", Set.of());

        ObservabilityDestinationTester.TestResponse bad = tester.testDraft(projectId, null, deniedInput);
        assertThat(bad.ok()).isFalse();
        assertThat(bad.httpStatus()).isEqualTo(401);
        assertThat(bad.details().kind()).isEqualTo("unauthorized");
        assertThat(bad.details().hint()).contains("public/secret key pair");
        assertThat(bad.message()).startsWith("HTTP 401").contains("bad key").doesNotContain(SECRET);
        assertThat(bad.toString()).doesNotContain(SECRET);
        assertThat(bad.testRunId()).isNotBlank();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> runs.requirePassing(projectId,
                ConnectionType.OBSERVABILITY_DESTINATION, bad.testRunId(), "hash-denied", Set.of()))
                .isInstanceOf(com.platform.application.connections.TestRequiredException.class);
    }
}
