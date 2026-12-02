package com.platform.application.handoff;

import com.platform.langchain4j.observability.OpenInferenceSpans;
import com.platform.persistence.jpa.entity.ConversationHandoffEntity;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.KIND_CHAIN;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.PLATFORM_ENVIRONMENT_ID_KEY;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.PLATFORM_PROJECT_ID_KEY;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.SESSION_ID_KEY;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.USER_ID_KEY;

/**
 * OpenInference spans for human handoff actions, exported like every other platform span (global
 * exporters + the project's observability destinations, routed by {@code platform.project_id};
 * secrets redacted per {@code platform.environment_id} at export time).
 *
 * <p>Span kind {@code CHAIN}; names {@link #START}, {@link #RELAY}, {@link #END}, {@link #INBOUND}.
 * An action that runs inside an agent turn (the {@code request_human_handoff} tool) nests under the
 * current span, so it is part of that turn's trace. Everything else (a V4 {@code live-agent-handoff}
 * action, a relayed user message, an inbound webhook event) is not part of an LLM turn and starts its
 * own short trace, carrying the routing attributes and {@code session.id} = the conversation id so
 * backends group it with the conversation's turns.
 *
 * <p>Custom attributes (no OpenInference convention exists for handoff): {@code handoff.id},
 * {@code handoff.status}, {@code handoff.external_conversation_id}, {@code handoff.event_type},
 * {@code handoff.trigger}, {@code handoff.queue_id}, {@code handoff.integration_id},
 * {@code handoff.human_agent.name}/{@code .id}, {@code handoff.end_reason}. Message text (the
 * relayed user message, the human agent's message, reason/summary) only goes into
 * {@code input.value}/{@code output.value}, so content capture and export-time stripping apply.
 */
@Component
public class HandoffTracing {

    public static final String START = "handoff.start";
    public static final String RELAY = "handoff.relay";
    public static final String END = "handoff.end";
    public static final String INBOUND = "handoff.inbound";

    public static final String HANDOFF_ID = "handoff.id";
    public static final String STATUS = "handoff.status";
    public static final String EXTERNAL_CONVERSATION_ID = "handoff.external_conversation_id";
    public static final String EVENT_TYPE = "handoff.event_type";
    public static final String EVENT_ID = "handoff.event_id";
    public static final String TRIGGER = "handoff.trigger";
    public static final String QUEUE_ID = "handoff.queue_id";
    public static final String INTEGRATION_ID = "handoff.integration_id";
    public static final String HUMAN_AGENT_NAME = "handoff.human_agent.name";
    public static final String HUMAN_AGENT_ID = "handoff.human_agent.id";
    public static final String END_REASON = "handoff.end_reason";

    private static final HandoffTracing NOOP =
            new HandoffTracing(OpenTelemetry.noop().getTracer("com.platform.handoff"), new OpenInferenceSpans(false));

    private final Tracer tracer;
    private final OpenInferenceSpans spans;
    public HandoffTracing(Tracer tracer, OpenInferenceSpans spans) {
        this.tracer = tracer;
        this.spans = spans;
    }

    /** Records nothing (unit tests, no Spring context). */
    public static HandoffTracing noop() {
        return NOOP;
    }

    /** Where a handoff span belongs: its conversation (session), environment and project. */
    public record Target(UUID conversationId, UUID environmentId, UUID projectId, String userId) {
    }

    /**
     * Runs {@code body} inside a new {@code CHAIN} span named {@code name}: a child of the current
     * span when there is one (an agent turn), else a trace root carrying the routing attributes. The
     * span is current while {@code body} runs. Status is OK unless {@link Op#fail} was called or
     * {@code body} threw (recorded and rethrown).
     */
    public <T> T trace(String name, Target target, Function<Op, T> body) {
        Context parent = Context.current();
        boolean root = !Span.fromContext(parent).getSpanContext().isValid();
        SpanBuilder builder = tracer.spanBuilder(name).setParent(parent).setSpanKind(SpanKind.INTERNAL);
        if (target != null) {
            // On the builder so PlatformSampler sees the project on a root span.
            if (root && target.environmentId() != null) {
                builder.setAttribute(PLATFORM_ENVIRONMENT_ID_KEY, target.environmentId().toString());
            }
            if (root && target.projectId() != null) {
                builder.setAttribute(PLATFORM_PROJECT_ID_KEY, target.projectId().toString());
            }
            if (target.conversationId() != null) {
                builder.setAttribute(SESSION_ID_KEY, target.conversationId().toString());
            }
            if (root && target.userId() != null && !target.userId().isBlank()) {
                builder.setAttribute(USER_ID_KEY, target.userId());
            }
        }
        Span span = builder.startSpan();
        Op op = new Op(span);
        if (span.isRecording()) {
            spans.kind(span, KIND_CHAIN);
        }
        try (Scope ignored = parent.with(span).makeCurrent()) {
            T result = body.apply(op);
            if (!op.failed) {
                span.setStatus(StatusCode.OK);
            }
            return result;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    /** The open handoff span; every setter is a no-op on a non-recording span. */
    public final class Op {
        private final Span span;
        private boolean failed;

        Op(Span span) {
            this.span = span;
        }

        public boolean recording() {
            return span.isRecording();
        }

        /** The handoff row's identity, status, trigger, queue, human agent and end reason. */
        public Op handoff(ConversationHandoffEntity handoff) {
            if (handoff == null || !span.isRecording()) {
                return this;
            }
            attr(HANDOFF_ID, handoff.getId() == null ? null : handoff.getId().toString());
            attr(STATUS, handoff.getStatus());
            attr(EXTERNAL_CONVERSATION_ID, handoff.getExternalConversationId());
            attr(TRIGGER, handoff.getTriggerSource());
            attr(QUEUE_ID, handoff.getQueueId());
            attr(INTEGRATION_ID, handoff.getIntegrationId() == null ? null : handoff.getIntegrationId().toString());
            attr(HUMAN_AGENT_NAME, handoff.getAgentName());
            attr(HUMAN_AGENT_ID, handoff.getAgentExternalId());
            attr(END_REASON, handoff.getEndReason());
            return this;
        }

        public Op attr(String key, String value) {
            if (value != null && span.isRecording()) {
                span.setAttribute(key, value);
            }
            return this;
        }

        public Op attr(String key, long value) {
            if (span.isRecording()) {
                span.setAttribute(key, value);
            }
            return this;
        }

        /** {@code input.value} (content: honours content capture). */
        public Op input(String value) {
            spans.input(span, value, OpenInferenceSpans.mimeOf(value));
            return this;
        }

        /** {@code output.value} (content: honours content capture). */
        public Op output(String value) {
            spans.output(span, value, OpenInferenceSpans.mimeOf(value));
            return this;
        }

        public Op metadata(Map<String, ?> metadata) {
            spans.metadata(span, metadata);
            return this;
        }

        /** A span event, e.g. a non-fatal failure of one outbound call. */
        public Op event(String name, Map<String, String> attributes) {
            if (span.isRecording()) {
                var builder = Attributes.builder();
                attributes.forEach((k, v) -> {
                    if (v != null) {
                        builder.put(AttributeKey.stringKey(k), v);
                    }
                });
                span.addEvent(name, builder.build());
            }
            return this;
        }

        /** Marks the span ERROR with {@code message} (redacted at export like every string). */
        public Op fail(String message) {
            failed = true;
            span.setStatus(StatusCode.ERROR, message == null ? "failed" : message);
            return this;
        }
    }
}
