package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.OpenInferenceAttributes;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;

import java.util.List;
import java.util.UUID;

/**
 * Records a trace only when someone will receive it: children follow their parent; a root span is
 * sampled when a global exporter exists, or when its {@code platform.project_id} (set on the span
 * builder, so it's visible here) has an enabled destination. Everything else is dropped at creation,
 * so with nothing configured spans are non-recording no-ops and listeners skip attribute building
 * ({@code span.isRecording()}).
 */
public final class PlatformSampler implements Sampler {

    private final boolean hasGlobalExporters;
    private final ProjectDestinationRouter router;

    public PlatformSampler(boolean hasGlobalExporters, ProjectDestinationRouter router) {
        this.hasGlobalExporters = hasGlobalExporters;
        this.router = router;
    }

    @Override
    public SamplingResult shouldSample(Context parentContext, String traceId, String name, SpanKind spanKind,
                                       Attributes attributes, List<LinkData> parentLinks) {
        SpanContext parent = Span.fromContext(parentContext).getSpanContext();
        if (parent.isValid()) {
            return parent.isSampled() ? SamplingResult.recordAndSample() : SamplingResult.drop();
        }
        if (hasGlobalExporters) {
            return SamplingResult.recordAndSample();
        }
        if (router == null || !router.anyDestinations()) {
            return SamplingResult.drop();
        }
        String projectId = attributes.get(OpenInferenceAttributes.PLATFORM_PROJECT_ID_KEY);
        if (projectId == null) {
            return SamplingResult.drop();
        }
        try {
            return router.hasDestinations(UUID.fromString(projectId)) ? SamplingResult.recordAndSample() : SamplingResult.drop();
        } catch (IllegalArgumentException e) {
            return SamplingResult.drop();
        }
    }

    @Override
    public String getDescription() {
        return "PlatformSampler{global=" + hasGlobalExporters + "}";
    }
}
