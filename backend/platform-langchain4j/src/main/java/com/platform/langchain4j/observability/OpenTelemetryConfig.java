package com.platform.langchain4j.observability;

import com.platform.langchain4j.observability.export.ObservabilityDestination;
import com.platform.langchain4j.observability.export.ObservabilityPreset;
import com.platform.langchain4j.observability.export.ObservabilityProperties;
import com.platform.langchain4j.observability.export.OtlpExporterFactory;
import com.platform.langchain4j.observability.export.OtlpHeaders;
import com.platform.langchain4j.observability.export.OtlpProtocol;
import com.platform.langchain4j.observability.export.PlatformSampler;
import com.platform.langchain4j.observability.export.PlatformSpanProcessor;
import com.platform.langchain4j.observability.export.ProjectDestinationRouter;
import com.platform.langchain4j.observability.export.ProjectObservabilityPort;
import com.platform.langchain4j.observability.export.SanitizingSpanExporter;
import com.platform.langchain4j.observability.export.SecretRedactorLookup;
import com.platform.langchain4j.variables.ToolVariablesPort;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Vendor-neutral trace export: a real OpenTelemetry SDK whose spans carry OpenInference attributes
 * (see {@link OpenInferenceAttributes}) and go out over OTLP to any number of destinations at once.
 *
 * <ul>
 *   <li><b>Global exporters</b>: {@code platform.observability.exporters[n]} (see
 *       {@link ObservabilityProperties} for the env-var form). Each enabled one gets its own
 *       {@link BatchSpanProcessor} over a {@link SanitizingSpanExporter} (secret redaction, optional
 *       content stripping) over an OTLP http/protobuf or gRPC exporter.</li>
 *   <li><b>Per-project destinations</b>: {@code observability_destinations} rows, routed by
 *       {@link ProjectDestinationRouter} on each span's {@code platform.project_id}.</li>
 *   <li><b>Nothing configured</b>: {@link PlatformSampler} drops every span at creation — no
 *       recording, no exporter threads, no network, no errors.</li>
 * </ul>
 *
 * <p>No trace backend is bundled; Langfuse, for example, is reachable as an external OTLP
 * destination ({@link ObservabilityPreset#LANGFUSE}).
 */
@Configuration
@EnableConfigurationProperties(ObservabilityProperties.class)
public class OpenTelemetryConfig {

    private static final Logger log = LoggerFactory.getLogger(OpenTelemetryConfig.class);
    private static final String INSTRUMENTATION_SCOPE = "com.platform.langchain4j";

    @Bean
    public OtlpExporterFactory otlpExporterFactory() {
        return new OtlpExporterFactory();
    }

    @Bean
    public SecretRedactorLookup secretRedactorLookup(ObjectProvider<ToolVariablesPort> toolVariablesPort,
                                                     ObservabilityProperties properties) {
        return new SecretRedactorLookup(toolVariablesPort::getIfAvailable, properties.getCacheTtl());
    }

    @Bean
    public ProjectDestinationRouter projectDestinationRouter(ObjectProvider<ProjectObservabilityPort> port,
                                                             OtlpExporterFactory exporterFactory,
                                                             SecretRedactorLookup redactors,
                                                             ObservabilityProperties properties) {
        return new ProjectDestinationRouter(port::getIfAvailable,
                destination -> BatchSpanProcessor.builder(new SanitizingSpanExporter(
                                exporterFactory.create(destination, null),
                                properties.isCaptureContent() && destination.captureContent(),
                                redactors,
                                destination.resourceAttributes()))
                        .build(),
                properties.getCacheTtl());
    }

    @Bean
    public OpenInferenceSpans openInferenceSpans(ObservabilityProperties properties) {
        return new OpenInferenceSpans(properties.isCaptureContent());
    }

    @Bean(destroyMethod = "close")
    public OpenTelemetrySdk openTelemetrySdk(ObservabilityProperties properties,
                                             OtlpExporterFactory exporterFactory,
                                             SecretRedactorLookup redactors,
                                             ProjectDestinationRouter router) {
        List<SpanProcessor> global = new ArrayList<>();
        for (GlobalExporter exporter : globalExporters(properties)) {
            ObservabilityDestination destination = exporter.destination();
            global.add(BatchSpanProcessor.builder(new SanitizingSpanExporter(
                            exporterFactory.create(destination, exporter.timeout()),
                            destination.captureContent(),
                            redactors,
                            Map.of()))
                    .build());
            log.info("Trace export enabled: {} ({} {}, content capture {})", destination.name(),
                    destination.protocol().wireName(), destination.endpoint(), destination.captureContent() ? "on" : "off");
        }
        if (global.isEmpty()) {
            log.info("No global trace exporters configured (platform.observability.exporters); "
                    + "spans are only recorded for projects with observability destinations.");
        }

        Resource resource = Resource.getDefault().merge(Resource.create(Attributes.builder()
                .put("service.name", properties.getServiceName())
                .put(OpenInferenceAttributes.PROJECT_NAME_RESOURCE, properties.getProjectName())
                .build()));

        SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
                .setSampler(new PlatformSampler(!global.isEmpty(), router))
                .addSpanProcessor(new PlatformSpanProcessor(global, router))
                .setResource(resource)
                .build();

        // Deliberately NOT buildAndRegisterGlobal(): the process-wide GlobalOpenTelemetry singleton
        // throws on a second registration, fatal for a Spring context restart (devtools, cached
        // test contexts). Wired as an ordinary bean instead.
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();
        OpenInferenceTracing.install(sdk.getTracer(INSTRUMENTATION_SCOPE), new OpenInferenceSpans(properties.isCaptureContent()));
        return sdk;
    }

    @Bean
    public Tracer tracer(OpenTelemetrySdk openTelemetrySdk) {
        return openTelemetrySdk.getTracer(INSTRUMENTATION_SCOPE);
    }

    /** One resolved {@code platform.observability.exporters[n]} entry. */
    public record GlobalExporter(ObservabilityDestination destination, Duration timeout) {
    }

    /**
     * Resolves {@code platform.observability.exporters} into destinations: disabled entries and
     * entries without an endpoint (neither explicit nor from a preset) are skipped; the effective
     * content flag is the global flag AND the exporter's own.
     */
    public static List<GlobalExporter> globalExporters(ObservabilityProperties properties) {
        List<GlobalExporter> result = new ArrayList<>();
        List<ObservabilityProperties.Exporter> exporters = properties.getExporters();
        for (int i = 0; i < exporters.size(); i++) {
            ObservabilityProperties.Exporter e = exporters.get(i);
            if (e == null || Boolean.FALSE.equals(e.getEnabled())) {
                continue;
            }
            ObservabilityPreset preset = ObservabilityPreset.find(e.getPreset()).orElse(null);
            if (e.getPreset() != null && !e.getPreset().isBlank() && preset == null) {
                throw new IllegalStateException("platform.observability.exporters[" + i + "].preset: unknown preset '"
                        + e.getPreset() + "'");
            }
            String endpoint = e.getEndpoint() != null && !e.getEndpoint().isBlank()
                    ? e.getEndpoint().trim()
                    : preset != null ? preset.defaultEndpoint() : null;
            if (endpoint == null) {
                continue;
            }
            OtlpProtocol protocol = OtlpProtocol.parse(e.getProtocol());
            if (protocol == null) {
                protocol = preset != null ? preset.defaultProtocol() : OtlpProtocol.HTTP_PROTOBUF;
            }
            String name = e.getName() != null && !e.getName().isBlank() ? e.getName()
                    : preset != null ? preset.id() : "exporter-" + i;
            boolean capture = properties.isCaptureContent() && !Boolean.FALSE.equals(e.getCaptureContent());
            result.add(new GlobalExporter(new ObservabilityDestination(
                    UUID.nameUUIDFromBytes(("global-exporter-" + i).getBytes(StandardCharsets.UTF_8)),
                    null, name, preset != null ? preset.id() : "otlp", endpoint, protocol,
                    OtlpHeaders.parse(e.getHeaders()), capture, Map.of()), e.getTimeout()));
        }
        return result;
    }
}
