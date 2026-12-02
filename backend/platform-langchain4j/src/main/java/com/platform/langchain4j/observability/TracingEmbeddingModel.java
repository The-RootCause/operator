package com.platform.langchain4j.observability;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.listener.EmbeddingModelErrorContext;
import dev.langchain4j.model.embedding.listener.EmbeddingModelListener;
import dev.langchain4j.model.embedding.listener.EmbeddingModelRequestContext;
import dev.langchain4j.model.embedding.listener.EmbeddingModelResponseContext;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;

import java.util.List;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.*;

/**
 * OpenInference {@code EMBEDDING} spans for retrieval-time query embeddings, via LangChain4j's own
 * {@link EmbeddingModelListener} hook ({@link EmbeddingModel#addListener}). Only emitted when a
 * recording span is current (i.e. inside a {@code RETRIEVER} span of a traced turn): bulk ingestion
 * embeddings outside a turn would otherwise each become a disconnected root trace.
 */
public final class TracingEmbeddingModel {

    private static final String SPAN_KEY = TracingEmbeddingModel.class.getName() + ".span";

    private TracingEmbeddingModel() {
    }

    public static EmbeddingModel wrap(EmbeddingModel model) {
        return model == null ? null : model.addListener(new Listener());
    }

    static final class Listener implements EmbeddingModelListener {

        @Override
        public void onRequest(EmbeddingModelRequestContext ctx) {
            if (!Span.current().isRecording()) {
                return;
            }
            OpenInferenceSpans spans = OpenInferenceTracing.spans();
            String modelName = safeModelName(ctx.embeddingModel());
            Span span = OpenInferenceTracing.tracer().spanBuilder(modelName != null ? "embed " + modelName : "embed").startSpan();
            spans.kind(span, KIND_EMBEDDING);
            if (modelName != null) {
                span.setAttribute(EMBEDDING_MODEL_NAME, modelName);
            }
            List<TextSegment> segments = ctx.textSegments();
            if (spans.captureContent() && segments != null) {
                for (int i = 0; i < segments.size(); i++) {
                    span.setAttribute(indexed(EMBEDDING_EMBEDDINGS, i, EMBEDDING_TEXT), segments.get(i).text());
                }
            }
            ctx.attributes().put(SPAN_KEY, span);
        }

        @Override
        public void onResponse(EmbeddingModelResponseContext ctx) {
            if (ctx.attributes().remove(SPAN_KEY) instanceof Span span) {
                if (ctx.response() != null && ctx.response().tokenUsage() != null
                        && ctx.response().tokenUsage().inputTokenCount() != null) {
                    span.setAttribute(LLM_TOKEN_COUNT_PROMPT, ctx.response().tokenUsage().inputTokenCount().longValue());
                }
                span.setStatus(StatusCode.OK);
                span.end();
            }
        }

        @Override
        public void onError(EmbeddingModelErrorContext ctx) {
            if (ctx.attributes().remove(SPAN_KEY) instanceof Span span) {
                span.recordException(ctx.error());
                span.setStatus(StatusCode.ERROR, ctx.error() == null ? "error" : ctx.error().getClass().getSimpleName());
                span.end();
            }
        }

        private static String safeModelName(EmbeddingModel model) {
            try {
                return model == null ? null : model.modelName();
            } catch (RuntimeException e) {
                return null;
            }
        }
    }
}
