package com.platform.langchain4j.observability;

import com.platform.domain.KnowledgeBase;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.*;

/**
 * An OpenInference {@code RETRIEVER} span per knowledge-base lookup: {@code input.value} = the
 * (possibly compressed) query, {@code retrieval.documents.N.document.{id,score,content,metadata}}.
 * The span is made current for the synchronous duration of the lookup (opened and closed on the
 * same thread), so the query-embedding ({@code EMBEDDING}) and re-ranking ({@code RERANKER}) spans
 * created inside it nest underneath. Parented on the conversation's running AGENT span.
 */
public final class TracingContentRetriever implements ContentRetriever {

    private final ContentRetriever delegate;
    private final String name;
    private final UUID knowledgeBaseId;
    private final AgentInvocationSpanRegistry registry;
    private final UUID conversationId;

    public TracingContentRetriever(ContentRetriever delegate, String name, UUID knowledgeBaseId,
                                   AgentInvocationSpanRegistry registry, UUID conversationId) {
        this.delegate = delegate;
        this.name = name;
        this.knowledgeBaseId = knowledgeBaseId;
        this.registry = registry;
        this.conversationId = conversationId;
    }

    /** Wraps each retriever; {@code knowledgeBases} supplies names when the lists line up. */
    public static List<ContentRetriever> wrapAll(List<ContentRetriever> retrievers, List<KnowledgeBase> knowledgeBases,
                                                 AgentInvocationSpanRegistry registry, UUID conversationId) {
        List<ContentRetriever> wrapped = new ArrayList<>(retrievers.size());
        boolean aligned = knowledgeBases != null && knowledgeBases.size() == retrievers.size();
        for (int i = 0; i < retrievers.size(); i++) {
            KnowledgeBase kb = aligned ? knowledgeBases.get(i) : null;
            wrapped.add(new TracingContentRetriever(retrievers.get(i), kb != null ? kb.slug() : null,
                    kb != null ? kb.id() : null, registry, conversationId));
        }
        return wrapped;
    }

    @Override
    public List<Content> retrieve(Query query) {
        OpenInferenceSpans spans = OpenInferenceTracing.spans();
        Context parentContext = registry != null && conversationId != null
                ? registry.parentContextForConversation(conversationId) : null;
        if (parentContext == null) {
            parentContext = Context.current();
        }
        Span span = OpenInferenceTracing.tracer()
                .spanBuilder(name != null ? "retrieve " + name : "retrieve")
                .setParent(parentContext)
                .setSpanKind(SpanKind.INTERNAL)
                .startSpan();
        if (span.isRecording()) {
            spans.kind(span, KIND_RETRIEVER);
            spans.input(span, query.text(), MIME_TEXT);
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (name != null) {
                metadata.put("knowledge_base", name);
            }
            if (knowledgeBaseId != null) {
                metadata.put("knowledge_base_id", knowledgeBaseId.toString());
            }
            spans.metadata(span, metadata);
        }
        try (Scope ignored = parentContext.with(span).makeCurrent()) {
            List<Content> contents = delegate.retrieve(query);
            spans.documents(span, RETRIEVAL_DOCUMENTS, contents);
            span.setStatus(StatusCode.OK);
            return contents;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }
}
