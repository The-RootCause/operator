package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.OpenInferenceAttributes;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.exporter.internal.otlp.traces.TraceRequestMarshaler;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * "Send test span": builds one small CHAIN span for a destination and either encodes it as an OTLP
 * {@code ExportTraceServiceRequest} protobuf body (http/protobuf — the caller POSTs it itself through
 * its SSRF-pinned HTTP client so it can report the real status code) or exports it through the SDK's
 * gRPC exporter (grpc — only success/failure is observable there).
 */
public final class TestSpans {

    public static final String TEST_SPAN_NAME = "platform.test_span";

    private TestSpans() {
    }

    /**
     * @param failure the export failure (gRPC), for classification by the caller; {@code null} on success
     * @param traceId the test span's 32-hex trace id
     */
    public record Result(boolean success, Integer statusCode, String message, long latencyMs, Throwable failure, String traceId) {
    }

    public static SpanData testSpan(ObservabilityDestination destination, String serviceName) {
        List<SpanData> captured = new CopyOnWriteArrayList<>();
        SpanExporter capture = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                captured.addAll(spans);
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };
        AttributesBuilder resource = Attributes.builder().put("service.name", serviceName == null ? "platform-backend" : serviceName);
        destination.resourceAttributes().forEach(resource::put);
        try (SdkTracerProvider provider = SdkTracerProvider.builder()
                .setResource(Resource.getDefault().merge(Resource.create(resource.build())))
                .addSpanProcessor(SimpleSpanProcessor.create(capture))
                .build()) {
            Span span = provider.get("com.platform.langchain4j").spanBuilder(TEST_SPAN_NAME).startSpan();
            span.setAttribute(OpenInferenceAttributes.SPAN_KIND, OpenInferenceAttributes.KIND_CHAIN);
            span.setAttribute(OpenInferenceAttributes.INPUT_VALUE, "Test span from the agent platform");
            span.setAttribute(OpenInferenceAttributes.INPUT_MIME_TYPE, OpenInferenceAttributes.MIME_TEXT);
            span.setAttribute(OpenInferenceAttributes.OUTPUT_VALUE, "ok");
            span.setAttribute(OpenInferenceAttributes.OUTPUT_MIME_TYPE, OpenInferenceAttributes.MIME_TEXT);
            if (destination.projectId() != null) {
                span.setAttribute(OpenInferenceAttributes.PLATFORM_PROJECT_ID, destination.projectId().toString());
            }
            span.setAttribute(OpenInferenceAttributes.METADATA, "{\"test\":true,\"destination\":\"" + destination.id() + "\"}");
            span.end();
        }
        return captured.get(0);
    }

    /** OTLP/HTTP protobuf request body ({@code Content-Type: application/x-protobuf}). */
    public static byte[] httpProtobufBody(Collection<SpanData> spans) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            TraceRequestMarshaler.create(spans).writeBinaryTo(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Exports through the SDK exporter (used for gRPC destinations). */
    public static Result exportWithSdk(ObservabilityDestination destination, String serviceName, Duration timeout) {
        return exportWithSdk(destination, testSpan(destination, serviceName), timeout);
    }

    /** Exports {@code span} (from {@link #testSpan}) through the SDK exporter. */
    public static Result exportWithSdk(ObservabilityDestination destination, SpanData span, Duration timeout) {
        long started = System.nanoTime();
        Duration t = timeout == null ? OtlpExporterFactory.DEFAULT_TIMEOUT : timeout;
        SpanExporter exporter = new OtlpExporterFactory().create(destination, t);
        try {
            CompletableResultCode result = exporter.export(List.of(span))
                    .join(t.toMillis() + 1000, TimeUnit.MILLISECONDS);
            long latency = (System.nanoTime() - started) / 1_000_000;
            if (result.isSuccess()) {
                return new Result(true, null, "Exported 1 span over gRPC.", latency, null, span.getTraceId());
            }
            Throwable failure = result.getFailureThrowable();
            return new Result(false, null, failure == null ? "Export failed or timed out." : "Export failed: " + failure.getClass().getSimpleName(),
                    latency, failure, span.getTraceId());
        } finally {
            exporter.shutdown();
        }
    }
}
