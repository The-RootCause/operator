package com.platform.langchain4j.observability;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;

/**
 * Process-wide access to the platform tracer for instrumentation that is constructed outside Spring
 * (retrievers, rerankers and embedding models built per request). Set once by
 * {@link OpenTelemetryConfig}; defaults to a no-op tracer, so unit tests and code paths without the
 * Spring context simply record nothing.
 */
public final class OpenInferenceTracing {

    private static volatile Tracer tracer = OpenTelemetry.noop().getTracer("com.platform.langchain4j");
    private static volatile OpenInferenceSpans spans = new OpenInferenceSpans(true);

    private OpenInferenceTracing() {
    }

    public static Tracer tracer() {
        return tracer;
    }

    public static OpenInferenceSpans spans() {
        return spans;
    }

    /** Test hook as well as the production wiring point. */
    public static void install(Tracer newTracer, OpenInferenceSpans newSpans) {
        tracer = newTracer;
        spans = newSpans;
    }
}
