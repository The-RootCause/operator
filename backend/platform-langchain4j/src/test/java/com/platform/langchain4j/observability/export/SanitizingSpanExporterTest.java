package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.CapturingSpanExporter;
import com.platform.langchain4j.variables.ToolVariablesPort;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SanitizingSpanExporterTest {

    private static final String SECRET = "test-fake-exporter-secret";
    private final UUID env = UUID.randomUUID();

    private List<SpanData> export(boolean captureContent, ToolVariablesPort port, Map<String, String> overlay) {
        CapturingSpanExporter sink = new CapturingSpanExporter();
        SanitizingSpanExporter sanitizing = new SanitizingSpanExporter(sink, captureContent,
                new SecretRedactorLookup(() -> port, Duration.ofSeconds(30)), overlay);
        try (SdkTracerProvider provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(sanitizing)).build()) {
            Span span = provider.get("t").spanBuilder("tool").startSpan();
            span.setAttribute("platform.environment_id", env.toString());
            span.setAttribute("openinference.span.kind", "TOOL");
            span.setAttribute("input.value", "{\"auth\":\"Bearer " + SECRET + "\"}");
            span.setAttribute("output.value", "echo " + Base64.getEncoder().encodeToString(("user:" + SECRET).getBytes()));
            span.setAttribute("llm.input_messages.0.message.content", "my key is " + SECRET);
            span.setAttribute(AttributeKey.stringArrayKey("tag.tags"), List.of("a", SECRET));
            span.setAttribute("llm.token_count.total", 42L);
            span.addEvent("state.update", Attributes.of(AttributeKey.stringKey("state.key"), "token",
                    AttributeKey.stringKey("state.after"), "\"" + SECRET + "\""));
            span.recordException(new IllegalStateException("upstream said " + SECRET));
            span.setStatus(StatusCode.ERROR, "failed with " + SECRET);
            span.end();
        }
        return sink.spans;
    }

    private ToolVariablesPort portWithSecret() {
        ToolVariablesPort port = mock(ToolVariablesPort.class);
        when(port.loadSecretEnvironmentVariables(any())).thenReturn(Map.of("OPENAI_KEY", SECRET));
        return port;
    }

    private static String everything(SpanData span) {
        StringBuilder all = new StringBuilder(span.getName()).append(span.getStatus().getDescription());
        span.getAttributes().forEach((k, v) -> all.append(k.getKey()).append('=').append(v).append('\n'));
        span.getEvents().forEach(e -> e.getAttributes().forEach((k, v) -> all.append(k.getKey()).append('=').append(v).append('\n')));
        return all.toString();
    }

    @Test
    void redactsEnvironmentSecretsFromEveryExportedValue() {
        SpanData span = export(true, portWithSecret(), Map.of()).get(0);
        String all = everything(span);

        assertFalse(all.contains(SECRET), all);
        assertFalse(all.contains(Base64.getEncoder().encodeToString(("user:" + SECRET).getBytes())), "base64-embedded secret");
        assertTrue(span.getAttributes().get(AttributeKey.stringKey("input.value")).contains("[secret:OPENAI_KEY]"));
        assertTrue(span.getStatus().getDescription().contains("[secret:OPENAI_KEY]"));
        assertEquals(42L, span.getAttributes().get(AttributeKey.longKey("llm.token_count.total")));
    }

    @Test
    void captureContentOffStripsBodiesButKeepsMetadata() {
        SpanData span = export(false, portWithSecret(), Map.of()).get(0);

        assertNull(span.getAttributes().get(AttributeKey.stringKey("input.value")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("output.value")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("llm.input_messages.0.message.content")));
        assertNull(span.getEvents().get(0).getAttributes().get(AttributeKey.stringKey("state.after")));
        assertEquals("token", span.getEvents().get(0).getAttributes().get(AttributeKey.stringKey("state.key")));
        assertEquals("TOOL", span.getAttributes().get(AttributeKey.stringKey("openinference.span.kind")));
        assertEquals(42L, span.getAttributes().get(AttributeKey.longKey("llm.token_count.total")));
    }

    @Test
    void failsClosedOnContentWhenSecretsCannotBeLoaded() {
        ToolVariablesPort broken = mock(ToolVariablesPort.class);
        when(broken.loadSecretEnvironmentVariables(any())).thenThrow(new RuntimeException("db down"));
        SpanData span = export(true, broken, Map.of()).get(0);

        assertNull(span.getAttributes().get(AttributeKey.stringKey("input.value")));
        assertNull(span.getAttributes().get(AttributeKey.stringKey("llm.input_messages.0.message.content")));
        assertNotNull(span.getAttributes().get(AttributeKey.stringKey("openinference.span.kind")));
    }

    @Test
    void appliesDestinationResourceOverlay() {
        SpanData span = export(true, null, Map.of("openinference.project.name", "acme")).get(0);
        assertEquals("acme", span.getResource().getAttribute(AttributeKey.stringKey("openinference.project.name")));
    }
}
