package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.OpenInferenceAttributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The single processor registered on the SDK: copies the routing/grouping attributes
 * ({@code platform.project_id}, {@code platform.environment_id}, {@code session.id},
 * {@code user.id}) from a parent span onto each child at start — so they only need to be set on a
 * turn's root AGENT span — then fans every ended, sampled span out to the global exporters (each its
 * own {@code BatchSpanProcessor}) and to the span's project destinations
 * ({@link ProjectDestinationRouter}).
 */
public final class PlatformSpanProcessor implements SpanProcessor {

    private final List<SpanProcessor> global;
    private final ProjectDestinationRouter router;

    public PlatformSpanProcessor(List<SpanProcessor> global, ProjectDestinationRouter router) {
        this.global = List.copyOf(global);
        this.router = router;
    }

    @Override
    public void onStart(Context parentContext, ReadWriteSpan span) {
        Span parent = Span.fromContext(parentContext);
        if (parent instanceof ReadableSpan readableParent) {
            for (AttributeKey<String> key : OpenInferenceAttributes.INHERITED_KEYS) {
                String value = readableParent.getAttribute(key);
                if (value != null && span.getAttribute(key) == null) {
                    span.setAttribute(key, value);
                }
            }
        }
        if (!span.getSpanContext().isSampled()) {
            return;
        }
        for (SpanProcessor p : global) {
            p.onStart(parentContext, span);
        }
        if (router != null) {
            UUID projectId = ProjectDestinationRouter.projectIdOf(span);
            if (projectId != null) {
                router.onStart(parentContext, span, projectId);
            }
        }
    }

    @Override
    public boolean isStartRequired() {
        return true;
    }

    @Override
    public void onEnd(ReadableSpan span) {
        if (!span.getSpanContext().isSampled()) {
            return;
        }
        for (SpanProcessor p : global) {
            p.onEnd(span);
        }
        if (router != null) {
            UUID projectId = ProjectDestinationRouter.projectIdOf(span);
            if (projectId != null) {
                router.onEnd(span, projectId);
            }
        }
    }

    @Override
    public boolean isEndRequired() {
        return true;
    }

    @Override
    public CompletableResultCode forceFlush() {
        List<CompletableResultCode> results = new ArrayList<>();
        global.forEach(p -> results.add(p.forceFlush()));
        if (router != null) {
            results.add(router.forceFlush());
        }
        return CompletableResultCode.ofAll(results);
    }

    @Override
    public CompletableResultCode shutdown() {
        List<CompletableResultCode> results = new ArrayList<>();
        global.forEach(p -> results.add(p.shutdown()));
        if (router != null) {
            results.add(router.shutdown());
        }
        return CompletableResultCode.ofAll(results);
    }
}
