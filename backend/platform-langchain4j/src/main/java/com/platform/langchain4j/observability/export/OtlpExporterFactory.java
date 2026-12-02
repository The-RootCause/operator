package com.platform.langchain4j.observability.export;

import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporterBuilder;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporterBuilder;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.time.Duration;

/** Builds the raw OTLP exporter for one destination (no sanitizing — see {@link SanitizingSpanExporter}). */
public class OtlpExporterFactory {

    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    public SpanExporter create(ObservabilityDestination destination, Duration timeout) {
        Duration t = timeout == null ? DEFAULT_TIMEOUT : timeout;
        return switch (destination.protocol()) {
            case HTTP_PROTOBUF -> {
                OtlpHttpSpanExporterBuilder builder = OtlpHttpSpanExporter.builder()
                        .setEndpoint(destination.endpoint())
                        .setTimeout(t);
                destination.headers().forEach(builder::addHeader);
                yield builder.build();
            }
            case GRPC -> {
                OtlpGrpcSpanExporterBuilder builder = OtlpGrpcSpanExporter.builder()
                        .setEndpoint(destination.endpoint())
                        .setTimeout(t);
                destination.headers().forEach(builder::addHeader);
                yield builder.build();
            }
        };
    }
}
