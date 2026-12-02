package com.platform.application.function;

import com.platform.langchain4j.observability.OpenInferenceSpans;
import io.opentelemetry.api.OpenTelemetry;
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
import java.util.function.Supplier;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.KIND_CHAIN;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.KIND_TOOL;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.PLATFORM_ENVIRONMENT_ID_KEY;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.PLATFORM_PROJECT_ID_KEY;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.SESSION_ID_KEY;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.TOOL_NAME;

/**
 * OpenInference spans for function runs (docs/functions.md "Runs"): each run is its own trace whose
 * root is a {@code CHAIN} span {@code function.<slug>} carrying the routing attributes
 * ({@code platform.project_id}/{@code platform.environment_id}) and {@code session.id} = the
 * transcript id, so it reaches the project's destinations and groups with the conversation. LLM
 * child spans come for free from {@code TracingChatModelListener} (the run executes on one thread
 * with the CHAIN span current); {@code call_tool} steps get a {@code TOOL} child span here. Export
 * goes through the existing sanitized OTLP pipeline (secret redaction at export time).
 */
@Component
public class FunctionTracing {

    public static final String FUNCTION_SLUG = "function.slug";
    public static final String FUNCTION_RUN_ID = "function.run_id";
    public static final String FUNCTION_TRIGGER = "function.trigger";
    public static final String FUNCTION_STATUS = "function.status";
    public static final String FUNCTION_DURATION_MS = "function.duration_ms";
    public static final String FUNCTION_STEPS = "function.steps";
    /** Summed over the run's llm steps; custom keys (not llm.token_count.*) so trace UIs don't double count the child LLM spans. */
    public static final String FUNCTION_TOKENS_PROMPT = "function.token_count.prompt";
    public static final String FUNCTION_TOKENS_COMPLETION = "function.token_count.completion";
    public static final String FUNCTION_TOKENS_TOTAL = "function.token_count.total";

    private final Tracer tracer;
    private final OpenInferenceSpans spans;
    public FunctionTracing(Tracer tracer, OpenInferenceSpans spans) {
        this.tracer = tracer;
        this.spans = spans;
    }

    public static FunctionTracing noop() {
        return new FunctionTracing(OpenTelemetry.noop().getTracer("com.platform.functions"), new OpenInferenceSpans(false));
    }

    /** The open CHAIN span of one run. */
    public final class Run implements AutoCloseable {
        private final Span span;
        private final Scope scope;

        Run(Span span, Scope scope) {
            this.span = span;
            this.scope = scope;
        }

        public void input(String json) {
            spans.input(span, json, OpenInferenceSpans.mimeOf(json));
        }

        public void finish(boolean succeeded, String status, String outputJson, String error) {
            if (span.isRecording()) {
                span.setAttribute(FUNCTION_STATUS, status);
                spans.output(span, outputJson, OpenInferenceSpans.mimeOf(outputJson));
                if (succeeded) {
                    span.setStatus(StatusCode.OK);
                } else {
                    span.setStatus(StatusCode.ERROR, error == null ? "failed" : error);
                }
            }
        }

        /** Duration, executed step count and summed llm-step token usage of the run. */
        public void usage(long durationMs, int steps, long promptTokens, long completionTokens) {
            if (span.isRecording()) {
                span.setAttribute(FUNCTION_DURATION_MS, durationMs);
                span.setAttribute(FUNCTION_STEPS, steps);
                span.setAttribute(FUNCTION_TOKENS_PROMPT, promptTokens);
                span.setAttribute(FUNCTION_TOKENS_COMPLETION, completionTokens);
                span.setAttribute(FUNCTION_TOKENS_TOTAL, promptTokens + completionTokens);
            }
        }

        @Override
        public void close() {
            scope.close();
            span.end();
        }
    }

    public Run startRun(String slug, UUID runId, String trigger, UUID conversationId, UUID environmentId, UUID projectId) {
        SpanBuilder builder = tracer.spanBuilder("function." + slug).setParent(Context.root()).setSpanKind(SpanKind.INTERNAL);
        if (environmentId != null) {
            builder.setAttribute(PLATFORM_ENVIRONMENT_ID_KEY, environmentId.toString());
        }
        if (projectId != null) {
            builder.setAttribute(PLATFORM_PROJECT_ID_KEY, projectId.toString());
        }
        if (conversationId != null) {
            builder.setAttribute(SESSION_ID_KEY, conversationId.toString());
        }
        Span span = builder.startSpan();
        if (span.isRecording()) {
            spans.kind(span, KIND_CHAIN);
            span.setAttribute(FUNCTION_SLUG, slug);
            if (runId != null) {
                span.setAttribute(FUNCTION_RUN_ID, runId.toString());
            }
            span.setAttribute(FUNCTION_TRIGGER, trigger);
            spans.metadata(span, Map.of("function.slug", slug, "function.trigger", trigger));
        }
        return new Run(span, Context.current().with(span).makeCurrent());
    }

    /** Runs {@code body} inside a TOOL child span of the current span. */
    public <T> T tool(String toolSlug, String argumentsJson, Supplier<T> body, Function<T, String> output) {
        Span span = tracer.spanBuilder(toolSlug).setParent(Context.current()).setSpanKind(SpanKind.INTERNAL).startSpan();
        if (span.isRecording()) {
            spans.kind(span, KIND_TOOL);
            span.setAttribute(TOOL_NAME, toolSlug);
            spans.input(span, argumentsJson, OpenInferenceSpans.mimeOf(argumentsJson));
        }
        try (Scope ignored = Context.current().with(span).makeCurrent()) {
            T result = body.get();
            if (span.isRecording()) {
                String out = output.apply(result);
                spans.output(span, out, OpenInferenceSpans.mimeOf(out));
                span.setStatus(StatusCode.OK);
            }
            return result;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }
}
