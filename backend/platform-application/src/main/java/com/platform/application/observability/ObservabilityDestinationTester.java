package com.platform.application.observability;

import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.outbound.OutboundUrlPolicy;
import com.platform.application.outbound.OutboundUrlPolicy.BlockedOutboundTargetException;
import com.platform.langchain4j.observability.export.ObservabilityDestination;
import com.platform.langchain4j.observability.export.ObservabilityProperties;
import com.platform.langchain4j.observability.export.OtlpProtocol;
import com.platform.langchain4j.observability.export.TestSpans;
import com.platform.persistence.jpa.entity.ObservabilityDestinationEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.impl.EnglishReasonPhraseCatalog;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;

/**
 * "Send test span" (docs/integrations-contract.md §6 "Tests"): exports one {@link TestSpans#testSpan}
 * to a saved destination (enabled or not) or to the draft a wizard body describes. http/protobuf goes
 * through an Apache HttpClient 5 whose DNS resolver is the {@link ObservabilityEndpointUrlPolicy}
 * (pinned to vetted addresses, no redirects, no proxy, no cookies), so the real status code is
 * reported; grpc goes through the SDK exporter after the same endpoint check. The result's
 * {@code message} is a short sanitized summary (status line plus at most {@value #MAX_BODY_CHARS}
 * characters of printable response body, header values redacted) — request headers are never
 * echoed. The outcome is classified into a {@code kind} with a friendly {@code hint} and a
 * "where to look" pointer. Draft tests are recorded in the {@link TestRunRegistry}; saved tests on
 * the row ({@code last_test_*}) and in the audit log.
 */
@Service
public class ObservabilityDestinationTester implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ObservabilityDestinationTester.class);
    static final int MAX_BODY_CHARS = 300;
    private static final int MAX_BODY_READ = 4096;
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    public static final String KIND_OK = "ok";
    public static final String KIND_UNAUTHORIZED = "unauthorized";
    public static final String KIND_FORBIDDEN = "forbidden";
    public static final String KIND_NOT_FOUND = "not_found";
    public static final String KIND_CONNECTION_REFUSED = "connection_refused";
    public static final String KIND_TLS = "tls";
    public static final String KIND_TIMEOUT = "timeout";
    public static final String KIND_DNS = "dns";
    public static final String KIND_BLOCKED = "blocked";
    public static final String KIND_HTTP_ERROR = "http_error";
    public static final String KIND_ERROR = "error";

    /** The wire shape of both test endpoints ({@code testRunId} is null for a saved-destination test). */
    public record TestResponse(String testRunId, boolean ok, Integer httpStatus, long latencyMs, String message, Details details) {
    }

    public record Details(String kind, String hint, String endpoint, String protocol, String spanName, String traceId,
                          LookIn lookIn) {
    }

    public record LookIn(String text, String url) {
    }

    /** One send attempt, classified. */
    record Outcome(boolean ok, Integer httpStatus, String message, long latencyMs, String kind, String traceId) {
    }

    private final ObservabilityDestinationService destinations;
    private final ProjectObservabilityPortImpl port;
    private final OutboundUrlPolicy policy;
    private final TestRunRegistry testRuns;
    private final String serviceName;
    private final Duration timeout;
    private final CloseableHttpClient httpClient;

    @Autowired
    public ObservabilityDestinationTester(ObservabilityDestinationService destinations, ProjectObservabilityPortImpl port,
                                          ObservabilityEndpointUrlPolicy policy, ObservabilityProperties properties,
                                          TestRunRegistry testRuns) {
        this(destinations, port, policy, testRuns, properties.getServiceName(), DEFAULT_TIMEOUT);
    }

    ObservabilityDestinationTester(ObservabilityDestinationService destinations, ProjectObservabilityPortImpl port,
                                   OutboundUrlPolicy policy, TestRunRegistry testRuns, String serviceName, Duration timeout) {
        this.destinations = destinations;
        this.port = port;
        this.policy = policy;
        this.testRuns = testRuns;
        this.serviceName = serviceName == null || serviceName.isBlank() ? "platform-backend" : serviceName;
        this.timeout = timeout;
        this.httpClient = buildClient(policy, Timeout.ofMilliseconds(timeout.toMillis()));
    }

    private static CloseableHttpClient buildClient(OutboundUrlPolicy policy, Timeout timeout) {
        DnsResolver vettedResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return policy.resolveForFetch(host);
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
        return HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(vettedResolver)
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(timeout)
                                .setSocketTimeout(timeout)
                                .build())
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(timeout)
                        .setConnectionRequestTimeout(timeout)
                        .setRedirectsEnabled(false)
                        .build())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .build();
    }

    /**
     * Draft test ({@code POST …/observability-destinations/test}): validates the body like a save
     * (400 {@code InvalidFieldException}), sends the test span, records the run.
     */
    public TestResponse testDraft(UUID projectId, UUID destinationId, ObservabilityDestinationService.DestinationInput input) {
        ObservabilityDestinationService.Draft draft = destinations.draft(projectId, destinationId, input);
        Outcome outcome = send(draft.destination());
        String runId = testRuns.record(projectId, ConnectionType.OBSERVABILITY_DESTINATION, draft.hash(), outcome.ok(), Set.of());
        return response(runId, outcome, draft.destination(), draft.effective().settings());
    }

    /** Saved-destination test ({@code POST …/{id}/test}): records {@code last_test_*} and audits. */
    public TestResponse test(UUID projectId, UUID destinationId, String actor) {
        ObservabilityDestinationEntity row = destinations.require(projectId, destinationId);
        ProjectEntity project = destinations.project(projectId);
        ObservabilityDestination destination = null;
        Outcome outcome;
        try {
            destination = port.toDestination(row, project);
            outcome = send(destination);
        } catch (RuntimeException e) {
            log.warn("Observability test of destination {} failed: {}", destinationId, e.getClass().getSimpleName());
            outcome = new Outcome(false, null, "The destination could not be prepared (" + e.getClass().getSimpleName() + ").", 0,
                    KIND_ERROR, null);
        }
        destinations.recordLastTest(projectId, destinationId, outcome.ok(), outcome.httpStatus(), outcome.message());
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("success", outcome.ok());
        audit.put("statusCode", outcome.httpStatus());
        audit.put("kind", outcome.kind());
        audit.put("latencyMs", outcome.latencyMs());
        destinations.auditTest(projectId, destinationId, actor, audit);
        if (destination == null) {
            OtlpProtocol protocol;
            try {
                protocol = OtlpProtocol.parse(row.getProtocol());
            } catch (IllegalArgumentException e) {
                protocol = OtlpProtocol.HTTP_PROTOBUF;
            }
            destination = new ObservabilityDestination(row.getId(), row.getProjectId(), row.getName(), row.getPreset(),
                    row.getEndpoint(), protocol, Map.of(), row.isCaptureContent(), Map.of());
        }
        return response(null, outcome, destination, row.getSettings());
    }

    private TestResponse response(String runId, Outcome o, ObservabilityDestination d, Map<String, String> settings) {
        Details details = new Details(o.kind(), hint(o.kind(), d.preset(), o.httpStatus(), timeout),
                d.endpoint(), d.protocol().wireName(), TestSpans.TEST_SPAN_NAME, o.traceId(),
                lookIn(d.preset(), settings == null ? Map.of() : settings, d.resourceAttributes(), d.endpoint(), serviceName));
        return new TestResponse(runId, o.ok(), o.httpStatus(), o.latencyMs(), o.message(), details);
    }

    Outcome send(ObservabilityDestination destination) {
        long started = System.nanoTime();
        SpanData span = TestSpans.testSpan(destination, serviceName);
        String traceId = span.getTraceId();
        URI uri;
        try {
            uri = policy.parseForFetch(destination.endpoint());
            policy.resolveForFetch(OutboundUrlPolicy.hostOf(uri));
        } catch (UnknownHostException e) {
            return failure(e, null, started, traceId);
        } catch (RuntimeException e) {
            return failure(e, null, started, traceId);
        }
        if (destination.protocol() == OtlpProtocol.GRPC) {
            TestSpans.Result r = TestSpans.exportWithSdk(destination, span, timeout);
            String kind = r.success() ? KIND_OK : r.failure() == null ? KIND_ERROR : classify(null, r.failure());
            return new Outcome(r.success(), r.statusCode(), redact(r.message(), destination), r.latencyMs(), kind, traceId);
        }
        byte[] body = TestSpans.httpProtobufBody(List.of(span));
        HttpPost request = new HttpPost(uri);
        destination.headers().forEach(request::setHeader);
        request.setHeader("Content-Type", "application/x-protobuf");
        request.setEntity(new ByteArrayEntity(body, ContentType.create("application/x-protobuf")));
        try {
            Object[] response = httpClient.execute(request, r -> new Object[]{r.getCode(), r.getReasonPhrase(), readSnippet(r.getEntity())});
            int status = (Integer) response[0];
            String reason = (String) response[1];
            if (reason == null || reason.isBlank()) {
                reason = EnglishReasonPhraseCatalog.INSTANCE.getReason(status, Locale.ENGLISH);
            }
            String snippet = printable(redact((String) response[2], destination));
            String message = "HTTP " + status + (reason == null ? "" : " " + reason) + (snippet.isEmpty() ? "" : ": " + snippet);
            return new Outcome(status >= 200 && status < 300, status, message, elapsed(started), classify(status, null), traceId);
        } catch (IOException | RuntimeException e) {
            return failure(e, destination, started, traceId);
        }
    }

    private Outcome failure(Throwable e, ObservabilityDestination destination, long started, String traceId) {
        String kind = classify(null, e);
        String message = switch (kind) {
            case KIND_BLOCKED -> "Endpoint refused: " + rootOf(e, BlockedOutboundTargetException.class).getMessage();
            case KIND_DNS -> "The endpoint's host could not be resolved.";
            case KIND_TIMEOUT -> "Timed out after " + timeout.toSeconds() + " s.";
            case KIND_TLS -> "TLS handshake failed (" + rootOf(e, SSLException.class).getClass().getSimpleName() + ").";
            case KIND_CONNECTION_REFUSED -> "Connection refused.";
            default -> e instanceof IOException ? "Connection failed (" + e.getClass().getSimpleName() + ")."
                    : "Endpoint refused: " + (destination == null ? e.getMessage() : redact(e.getMessage(), destination));
        };
        return new Outcome(false, null, message, elapsed(started), kind, traceId);
    }

    private static Throwable rootOf(Throwable e, Class<? extends Throwable> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return t;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return e;
    }

    /**
     * Outcome kind: an HTTP status (2xx ok, 401, 403, 404, else http_error) or a failure (searched
     * along the cause chain: blocked, dns, timeout, tls, connection_refused, else error).
     */
    static String classify(Integer httpStatus, Throwable error) {
        if (httpStatus != null) {
            if (httpStatus >= 200 && httpStatus < 300) {
                return KIND_OK;
            }
            return switch (httpStatus) {
                case 401 -> KIND_UNAUTHORIZED;
                case 403 -> KIND_FORBIDDEN;
                case 404 -> KIND_NOT_FOUND;
                default -> KIND_HTTP_ERROR;
            };
        }
        int depth = 0;
        for (Throwable t = error; t != null && depth < 10; t = t.getCause(), depth++) {
            if (t instanceof BlockedOutboundTargetException) {
                return KIND_BLOCKED;
            }
            if (t instanceof UnknownHostException) {
                return KIND_DNS;
            }
            if (t instanceof SocketTimeoutException) {
                return KIND_TIMEOUT;
            }
            if (t instanceof SSLException) {
                return KIND_TLS;
            }
            if (t instanceof ConnectException) {
                return KIND_CONNECTION_REFUSED;
            }
        }
        return KIND_ERROR;
    }

    /** A friendly next step per kind (preset-aware for credential problems). */
    static String hint(String kind, String preset, Integer httpStatus, Duration timeout) {
        String p = preset == null ? "" : preset;
        return switch (kind) {
            case KIND_OK -> "The destination accepted the test span.";
            case KIND_UNAUTHORIZED -> switch (p) {
                case "langfuse" -> "Langfuse rejected the keys. Check the public/secret key pair and the region (EU and US are separate).";
                case "braintrust" -> "The key was rejected. Check the Braintrust API key.";
                case "arize" -> "The credentials were rejected. Check the space ID and the API key.";
                case "honeycomb" -> "The key was rejected. Check the Honeycomb ingest key and the region (US or EU).";
                case "datadog" -> "The key was rejected. Check the Datadog API key and that the endpoint matches your Datadog site.";
                case "phoenix" -> "The key was rejected. Check the Phoenix API key (only needed when Phoenix authentication is on).";
                case "otlp" -> "The collector rejected the request. Check the authentication headers.";
                default -> "The key was rejected. Check the API key.";
            };
            case KIND_FORBIDDEN -> switch (p) {
                case "braintrust" -> "The key isn't allowed to write there. Check the key's permissions and the project in \"Log to\".";
                case "honeycomb" -> "The key isn't allowed to send events. Use an ingest key with \"Send events\" permission.";
                case "langfuse" -> "Langfuse refused the request. Check that the keys belong to this project and region.";
                default -> "The key was accepted but isn't allowed to write traces here. Check its permissions.";
            };
            case KIND_NOT_FOUND -> "Nothing answered at that path. OTLP/HTTP trace endpoints usually end in /v1/traces.";
            case KIND_CONNECTION_REFUSED -> "Nothing is listening at that host and port. The collector must be reachable from the "
                    + "backend container, not just from your browser: localhost inside a container is the container itself "
                    + "(try the Docker service name or host.docker.internal).";
            case KIND_TLS -> "The TLS handshake failed: the certificate isn't trusted, or that port doesn't speak HTTPS. "
                    + "For a local collector, try http://.";
            case KIND_TIMEOUT -> "No answer within " + timeout.toSeconds() + " s. Check the host and port, and any firewall "
                    + "between the backend and the collector.";
            case KIND_DNS -> "The host name couldn't be resolved from the backend. Check the spelling, and that the backend "
                    + "container can resolve it.";
            case KIND_BLOCKED -> "That address is blocked for observability destinations. Private and loopback collectors "
                    + "need PLATFORM_OBSERVABILITY_ALLOW_PRIVATE_TARGETS=true on the backend; cloud metadata addresses are "
                    + "always blocked.";
            case KIND_HTTP_ERROR -> httpStatus != null && httpStatus >= 500
                    ? "The destination had a server error (HTTP " + httpStatus + "). Try again, or check its status page or logs."
                    : httpStatus != null && (httpStatus == 400 || httpStatus == 415)
                    ? "The destination didn't accept the payload. Check that the endpoint is an OTLP/HTTP traces endpoint "
                    + "(protobuf) and that the protocol matches."
                    : "The destination answered HTTP " + httpStatus + ". See the message for details.";
            default -> "The test span couldn't be sent. See the message for details.";
        };
    }

    /** Where the test span shows up, per preset; {@code url} is null when unknown. */
    static LookIn lookIn(String preset, Map<String, String> settings, Map<String, String> resource, String endpoint,
                         String serviceName) {
        String p = preset == null ? "otlp" : preset;
        String projectName = resource.get(ObservabilityPresetFields.PROJECT_NAME_RESOURCE);
        return switch (p) {
            case "braintrust" -> {
                String parent = settings.get("parent");
                yield new LookIn("Open Braintrust → project " + (parent == null ? "(your project)" : parent) + " → Logs",
                        "https://www.braintrust.dev/app");
            }
            case "phoenix" -> new LookIn("Open Phoenix → project " + (projectName == null ? "default" : projectName) + " → Traces",
                    origin(endpoint));
            case "arize" -> new LookIn("Open Arize AX → project " + (projectName == null ? "(your project)" : projectName)
                    + " → Traces", "https://app.arize.com");
            case "langfuse" -> new LookIn("Open Langfuse → your project → Tracing", origin(endpoint));
            case "honeycomb" -> {
                String dataset = settings.get("dataset");
                String host = hostOf(endpoint);
                yield new LookIn("Open Honeycomb → dataset " + (dataset == null ? serviceName : dataset) + " → Query",
                        host != null && host.contains(".eu1.") ? "https://ui.eu1.honeycomb.io" : "https://ui.honeycomb.io");
            }
            case "datadog" -> new LookIn("apm".equals(settings.get("product"))
                    ? "Open Datadog → APM → Traces" : "Open Datadog → LLM Observability → Traces", datadogSite(endpoint));
            default -> new LookIn("Look for a span named " + TestSpans.TEST_SPAN_NAME + " from service " + serviceName, null);
        };
    }

    private static final Pattern DATADOG_SITE = Pattern.compile("(?:^|\\.)(us3|us5|ap1|ap2)\\.datadoghq\\.com$");

    /** The Datadog app URL, only when the endpoint's host clearly names a site. */
    static String datadogSite(String endpoint) {
        String host = hostOf(endpoint);
        if (host == null) {
            return null;
        }
        Matcher m = DATADOG_SITE.matcher(host);
        if (m.find()) {
            return "https://" + m.group(1) + ".datadoghq.com";
        }
        if (host.equals("datadoghq.eu") || host.endsWith(".datadoghq.eu")) {
            return "https://app.datadoghq.eu";
        }
        if (host.equals("ddog-gov.com") || host.endsWith(".ddog-gov.com")) {
            return "https://app.ddog-gov.com";
        }
        if (host.equals("datadoghq.com") || host.endsWith(".datadoghq.com")) {
            return "https://app.datadoghq.com";
        }
        return null;
    }

    private static String hostOf(String endpoint) {
        try {
            String host = URI.create(endpoint).getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String origin(String endpoint) {
        try {
            URI uri = URI.create(endpoint);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() >= 0 ? ":" + uri.getPort() : "");
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String readSnippet(HttpEntity entity) throws IOException {
        if (entity == null) {
            return "";
        }
        try (InputStream in = entity.getContent()) {
            if (in == null) {
                return "";
            }
            return new String(in.readNBytes(MAX_BODY_READ), StandardCharsets.UTF_8);
        }
    }

    /** Collapses whitespace; returns "" for binary (e.g. a protobuf response) bodies; caps the length. */
    static String printable(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        long control = text.chars().filter(c -> c == 0xFFFD || (Character.isISOControl(c) && !Character.isWhitespace(c))).count();
        if (control > 0) {
            return "";
        }
        String collapsed = text.replaceAll("\\s+", " ").trim();
        return collapsed.length() > MAX_BODY_CHARS ? collapsed.substring(0, MAX_BODY_CHARS) + "…" : collapsed;
    }

    /** Never echo a header value back, even if the receiver reflects it in its body. */
    static String redact(String text, ObservabilityDestination destination) {
        if (text == null) {
            return "";
        }
        String out = text;
        for (String value : destination.headers().values()) {
            if (value == null) {
                continue;
            }
            if (value.length() >= 4) {
                out = out.replace(value, "[redacted]");
            }
            // Also the credential part of "Bearer <token>" / "Basic <b64>" style values.
            for (String part : value.split("\\s+")) {
                if (part.length() >= 8) {
                    out = out.replace(part, "[redacted]");
                }
            }
        }
        return out;
    }

    private static long elapsed(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    @Override
    public void destroy() throws IOException {
        httpClient.close();
    }
}
