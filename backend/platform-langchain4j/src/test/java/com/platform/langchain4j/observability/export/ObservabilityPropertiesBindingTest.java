package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.OpenTelemetryConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code platform.observability.*} binding from env vars and YAML-style keys, and exporter resolution. */
class ObservabilityPropertiesBindingTest {

    private static ObservabilityProperties bindEnv(Map<String, Object> env) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, env));
        return Binder.get(environment).bind("platform.observability", ObservabilityProperties.class)
                .orElseGet(ObservabilityProperties::new);
    }

    @Test
    void bindsIndexedEnvVarsIntoExporterList() {
        ObservabilityProperties props = bindEnv(Map.of(
                "PLATFORM_OBSERVABILITY_EXPORTERS_0_PRESET", "braintrust",
                "PLATFORM_OBSERVABILITY_EXPORTERS_0_HEADERS", "Authorization=Bearer sk-abc,x-bt-parent=project_name:demo",
                "PLATFORM_OBSERVABILITY_EXPORTERS_1_NAME", "local-phoenix",
                "PLATFORM_OBSERVABILITY_EXPORTERS_1_ENDPOINT", "http://phoenix:4317",
                "PLATFORM_OBSERVABILITY_EXPORTERS_1_PROTOCOL", "grpc",
                "PLATFORM_OBSERVABILITY_EXPORTERS_1_CAPTURECONTENT", "false",
                "PLATFORM_OBSERVABILITY_EXPORTERS_1_TIMEOUT", "5s",
                "PLATFORM_OBSERVABILITY_EXPORTERS_2_ENDPOINT", "http://disabled:4318/v1/traces",
                "PLATFORM_OBSERVABILITY_EXPORTERS_2_ENABLED", "false"));

        assertEquals(3, props.getExporters().size());
        List<OpenTelemetryConfig.GlobalExporter> exporters = OpenTelemetryConfig.globalExporters(props);
        assertEquals(2, exporters.size(), "disabled exporter skipped");

        ObservabilityDestination braintrust = exporters.get(0).destination();
        assertEquals("braintrust", braintrust.name());
        assertEquals("https://api.braintrust.dev/otel/v1/traces", braintrust.endpoint(), "preset default endpoint");
        assertEquals(OtlpProtocol.HTTP_PROTOBUF, braintrust.protocol());
        assertEquals("Bearer sk-abc", braintrust.headers().get("Authorization"));
        assertEquals("project_name:demo", braintrust.headers().get("x-bt-parent"));
        assertTrue(braintrust.captureContent());
        assertFalse(braintrust.toString().contains("sk-abc"), "toString never prints header values");

        OpenTelemetryConfig.GlobalExporter phoenix = exporters.get(1);
        assertEquals("local-phoenix", phoenix.destination().name());
        assertEquals(OtlpProtocol.GRPC, phoenix.destination().protocol());
        assertFalse(phoenix.destination().captureContent());
        assertEquals(Duration.ofSeconds(5), phoenix.timeout());
    }

    @Test
    void globalCaptureContentOffWinsOverExporterFlag() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("yaml", Map.of(
                "platform.observability.capture-content", "false",
                "platform.observability.exporters[0].endpoint", "http://collector:4318/v1/traces",
                "platform.observability.exporters[0].capture-content", "true")));
        ObservabilityProperties props = Binder.get(environment).bind("platform.observability", ObservabilityProperties.class).get();

        assertFalse(OpenTelemetryConfig.globalExporters(props).get(0).destination().captureContent());
    }

    @Test
    void noExportersConfiguredResolvesToEmpty() {
        assertTrue(OpenTelemetryConfig.globalExporters(bindEnv(Map.of())).isEmpty());
        // an entry with neither endpoint nor preset is ignored rather than failing startup
        assertTrue(OpenTelemetryConfig.globalExporters(bindEnv(Map.of(
                "PLATFORM_OBSERVABILITY_EXPORTERS_0_NAME", "empty"))).isEmpty());
    }

    @Test
    void unknownPresetFailsFast() {
        ObservabilityProperties props = bindEnv(Map.of("PLATFORM_OBSERVABILITY_EXPORTERS_0_PRESET", "nope"));
        assertThrows(IllegalStateException.class, () -> OpenTelemetryConfig.globalExporters(props));
    }

    @Test
    void headerParsingSplitsOnFirstEqualsAndDecodesPercent() {
        Map<String, String> headers = OtlpHeaders.parse("Authorization=Basic cGs6c2s=, x-a=b%20c ,,");
        assertEquals("Basic cGs6c2s=", headers.get("Authorization"));
        assertEquals("b c", headers.get("x-a"));
        assertThrows(IllegalArgumentException.class, () -> OtlpHeaders.parse("novalue"));
    }
}
