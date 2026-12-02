package com.platform.langchain4j.observability;

import dev.langchain4j.rag.query.Query;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.KIND_CHAIN;
import static com.platform.langchain4j.observability.OpenInferenceAttributes.MIME_TEXT;

/**
 * The agent-level query rewrite ({@code runtime.retrieval.queryTransform}, docs/retrieval.md) as a
 * {@code CHAIN} span {@code retrieval.query_transform}, parented on the conversation's running AGENT
 * span: {@code input.value} = the user's query, {@code output.value} = the search query, plus
 * {@code retrieval.query_transform.rewritten} / {@code .failed}. The rewrite model's own LLM span nests
 * underneath. <b>Fails open</b>: any exception from the delegate returns the original query.
 */
public final class TracingQueryTransformer implements QueryTransformer {

    private static final Logger log = LoggerFactory.getLogger(TracingQueryTransformer.class);
    public static final String SPAN_NAME = "retrieval.query_transform";
    public static final String REWRITTEN = "retrieval.query_transform.rewritten";
    public static final String FAILED = "retrieval.query_transform.failed";

    private final QueryTransformer delegate;
    private final AgentInvocationSpanRegistry registry;
    private final UUID conversationId;

    public TracingQueryTransformer(QueryTransformer delegate, AgentInvocationSpanRegistry registry, UUID conversationId) {
        this.delegate = delegate;
        this.registry = registry;
        this.conversationId = conversationId;
    }

    @Override
    public Collection<Query> transform(Query query) {
        OpenInferenceSpans spans = OpenInferenceTracing.spans();
        Context parent = registry != null && conversationId != null
                ? registry.parentContextForConversation(conversationId) : null;
        if (parent == null) {
            parent = Context.current();
        }
        Span span = OpenInferenceTracing.tracer().spanBuilder(SPAN_NAME).setParent(parent)
                .setSpanKind(SpanKind.INTERNAL).startSpan();
        if (span.isRecording()) {
            spans.kind(span, KIND_CHAIN);
            spans.input(span, query.text(), MIME_TEXT);
        }
        try (Scope ignored = parent.with(span).makeCurrent()) {
            Collection<Query> result = delegate.transform(query);
            if (result == null || result.isEmpty()) {
                result = List.of(query);
            }
            if (span.isRecording()) {
                String out = result.iterator().next().text();
                spans.output(span, out, MIME_TEXT);
                span.setAttribute(REWRITTEN, !query.text().equals(out));
                span.setAttribute(FAILED, false);
                span.setStatus(StatusCode.OK);
            }
            return result;
        } catch (RuntimeException e) {
            log.warn("Query rewrite failed — searching with the original query: {}", e.toString());
            if (span.isRecording()) {
                span.setAttribute(REWRITTEN, false);
                span.setAttribute(FAILED, true);
                span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            }
            return List.of(query);
        } finally {
            span.end();
        }
    }
}
