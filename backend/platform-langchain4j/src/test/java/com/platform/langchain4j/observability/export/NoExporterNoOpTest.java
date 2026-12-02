package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.OpenTelemetryConfig;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Nothing configured → spans are dropped at creation (non-recording), nothing is built, no errors. */
class NoExporterNoOpTest {

    @Test
    void noExportersAndNoDestinationsMeansNonRecordingSpans() {
        OpenTelemetryConfig config = new OpenTelemetryConfig();
        ObservabilityProperties props = new ObservabilityProperties();
        AtomicInteger processorsBuilt = new AtomicInteger();
        ProjectDestinationRouter router = new ProjectDestinationRouter(() -> null, d -> {
            processorsBuilt.incrementAndGet();
            throw new AssertionError("no exporter may be built");
        }, Duration.ofSeconds(30));
        try (OpenTelemetrySdk sdk = config.openTelemetrySdk(props, new OtlpExporterFactory(), SecretRedactorLookup.none(), router)) {
            Tracer tracer = config.tracer(sdk);
            Span root = tracer.spanBuilder("agent").setAttribute("platform.project_id", UUID.randomUUID().toString()).startSpan();
            Span child = tracer.spanBuilder("llm").setParent(io.opentelemetry.context.Context.root().with(root)).startSpan();
            assertFalse(root.isRecording());
            assertFalse(child.isRecording());
            assertFalse(root.getSpanContext().isSampled());
            child.end();
            root.end();
        }
        assertEquals(0, processorsBuilt.get());
    }

    @Test
    void projectWithDestinationIsSampledWhileOthersStayNoOp() {
        UUID withDest = UUID.randomUUID();
        ProjectObservabilityPort port = new ProjectObservabilityPort() {
            @Override
            public Optional<UUID> projectIdForEnvironment(UUID environmentId) {
                return Optional.empty();
            }

            @Override
            public List<ObservabilityDestination> enabledDestinations(UUID projectId) {
                return projectId.equals(withDest)
                        ? List.of(new ObservabilityDestination(UUID.randomUUID(), withDest, "d", "otlp", "http://127.0.0.1:1/v1/traces",
                        OtlpProtocol.HTTP_PROTOBUF, Map.of(), true, Map.of()))
                        : List.of();
            }

            @Override
            public boolean anyEnabledDestinations() {
                return true;
            }
        };
        ProjectDestinationRouter router = new ProjectDestinationRouter(() -> port,
                d -> io.opentelemetry.sdk.trace.SpanProcessor.composite(), Duration.ofSeconds(30));
        OpenTelemetryConfig config = new OpenTelemetryConfig();
        try (OpenTelemetrySdk sdk = config.openTelemetrySdk(new ObservabilityProperties(), new OtlpExporterFactory(),
                SecretRedactorLookup.none(), router)) {
            Tracer tracer = config.tracer(sdk);
            Span sampled = tracer.spanBuilder("a").setAttribute("platform.project_id", withDest.toString()).startSpan();
            Span dropped = tracer.spanBuilder("b").setAttribute("platform.project_id", UUID.randomUUID().toString()).startSpan();
            assertTrue(sampled.isRecording());
            assertFalse(dropped.isRecording());
            sampled.end();
            dropped.end();
        }
    }
}
