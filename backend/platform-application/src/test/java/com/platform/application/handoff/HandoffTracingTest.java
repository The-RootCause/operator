package com.platform.application.handoff;

import com.platform.langchain4j.observability.OpenInferenceSpans;
import com.platform.persistence.jpa.entity.ConversationHandoffEntity;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HandoffTracingTest {

    static final class Capture implements SpanExporter {
        final List<SpanData> spans = new CopyOnWriteArrayList<>();

        @Override
        public CompletableResultCode export(Collection<SpanData> batch) {
            spans.addAll(batch);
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

        SpanData named(String name) {
            return spans.stream().filter(s -> s.getName().equals(name)).findFirst().orElseThrow();
        }
    }

    final Capture capture = new Capture();
    final SdkTracerProvider provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(capture)).build();
    final Tracer tracer = provider.get("test");

    final UUID conversationId = UUID.randomUUID();
    final UUID environmentId = UUID.randomUUID();
    final UUID projectId = UUID.randomUUID();
    final HandoffTracing.Target target = new HandoffTracing.Target(conversationId, environmentId, projectId, "user-1");

    @AfterEach
    void close() {
        provider.close();
    }

    static String str(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    ConversationHandoffEntity handoff() {
        return ConversationHandoffEntity.builder().id(UUID.randomUUID()).conversationId(conversationId).projectId(projectId)
                .integrationId(UUID.randomUUID()).externalConversationId("desk-1").status("ACTIVE").triggerSource("TOOL")
                .queueId("billing").agentName("Sam").agentExternalId("a-7").build();
    }

    @Test
    void rootSpanCarriesRoutingSessionKindHandoffAttributesAndContent() {
        HandoffTracing tracing = new HandoffTracing(tracer, new OpenInferenceSpans(true));
        ConversationHandoffEntity handoff = handoff();
        String result = tracing.trace(HandoffTracing.INBOUND, target, op -> {
            op.handoff(handoff).attr(HandoffTracing.EVENT_TYPE, "message.received").output("Hi, Sam here.")
                    .metadata(Map.of("files", 0));
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
        SpanData span = capture.named(HandoffTracing.INBOUND);
        assertThat(span.getParentSpanContext().isValid()).isFalse();
        assertThat(str(span, "openinference.span.kind")).isEqualTo("CHAIN");
        assertThat(str(span, "platform.project_id")).isEqualTo(projectId.toString());
        assertThat(str(span, "platform.environment_id")).isEqualTo(environmentId.toString());
        assertThat(str(span, "session.id")).isEqualTo(conversationId.toString());
        assertThat(str(span, "user.id")).isEqualTo("user-1");
        assertThat(str(span, "handoff.id")).isEqualTo(handoff.getId().toString());
        assertThat(str(span, "handoff.status")).isEqualTo("ACTIVE");
        assertThat(str(span, "handoff.external_conversation_id")).isEqualTo("desk-1");
        assertThat(str(span, "handoff.trigger")).isEqualTo("TOOL");
        assertThat(str(span, "handoff.queue_id")).isEqualTo("billing");
        assertThat(str(span, "handoff.human_agent.name")).isEqualTo("Sam");
        assertThat(str(span, "handoff.human_agent.id")).isEqualTo("a-7");
        assertThat(str(span, "handoff.event_type")).isEqualTo("message.received");
        assertThat(str(span, "output.value")).isEqualTo("Hi, Sam here.");
        assertThat(str(span, "output.mime_type")).isEqualTo("text/plain");
        assertThat(str(span, "metadata")).isEqualTo("{\"files\":0}");
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.OK);
    }

    @Test
    void insideAnAgentTurnTheSpanNestsUnderTheCurrentSpanWithoutRootRoutingAttributes() {
        HandoffTracing tracing = new HandoffTracing(tracer, new OpenInferenceSpans(true));
        Span tool = tracer.spanBuilder("request_human_handoff").startSpan();
        try (Scope ignored = tool.makeCurrent()) {
            tracing.trace(HandoffTracing.START, target, op -> {
                assertThat(Span.current().getSpanContext().getSpanId())
                        .isNotEqualTo(tool.getSpanContext().getSpanId());
                return null;
            });
        } finally {
            tool.end();
        }
        SpanData start = capture.named(HandoffTracing.START);
        assertThat(start.getParentSpanId()).isEqualTo(tool.getSpanContext().getSpanId());
        assertThat(start.getTraceId()).isEqualTo(tool.getSpanContext().getTraceId());
        // Routing is inherited from the turn's root by PlatformSpanProcessor, not re-set here.
        assertThat(str(start, "platform.project_id")).isNull();
        assertThat(str(start, "session.id")).isEqualTo(conversationId.toString());
    }

    @Test
    void contentCaptureOffDropsInputAndOutputButKeepsMetadata() {
        HandoffTracing tracing = new HandoffTracing(tracer, new OpenInferenceSpans(false));
        tracing.trace(HandoffTracing.RELAY, target, op -> op.input("my card is 4111").output("sent").handoff(handoff()));
        SpanData span = capture.named(HandoffTracing.RELAY);
        assertThat(str(span, "input.value")).isNull();
        assertThat(str(span, "output.value")).isNull();
        assertThat(str(span, "handoff.status")).isEqualTo("ACTIVE");
    }

    @Test
    void failMarksErrorAndExceptionsAreRecordedAndRethrown() {
        HandoffTracing tracing = new HandoffTracing(tracer, new OpenInferenceSpans(true));
        tracing.trace(HandoffTracing.START, target, op -> op.fail("Handoff service create failed: HTTP 503"));
        assertThat(capture.named(HandoffTracing.START).getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(capture.named(HandoffTracing.START).getStatus().getDescription()).contains("503");

        assertThatThrownBy(() -> tracing.trace(HandoffTracing.END, target, op -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);
        SpanData end = capture.named(HandoffTracing.END);
        assertThat(end.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(end.getEvents()).anyMatch(e -> e.getName().equals("exception"));
    }

    @Test
    void noopRecordsNothingButStillRunsTheBody() {
        Integer result = HandoffTracing.noop().trace(HandoffTracing.START, target, op -> {
            assertThat(op.recording()).isFalse();
            op.handoff(handoff()).input("x").fail("y");
            return 42;
        });
        assertThat(result).isEqualTo(42);
        assertThat(capture.spans).isEmpty();
    }
}
