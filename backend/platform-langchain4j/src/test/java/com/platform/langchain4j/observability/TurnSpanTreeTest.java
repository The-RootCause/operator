package com.platform.langchain4j.observability;

import com.platform.langchain4j.observability.export.PlatformSampler;
import com.platform.langchain4j.observability.export.PlatformSpanProcessor;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.observability.api.event.AiServiceCompletedEvent;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.service.tool.ToolExecutor;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.platform.langchain4j.observability.CapturingSpanExporter.str;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * One chat turn's span tree with the production processor/sampler: AGENT root (session.id,
 * platform routing attrs) → RETRIEVER → RERANKER-less docs, LLM, TOOL (delegate) → child AGENT → LLM;
 * all one trace, session.id inherited everywhere, SECRET-bound tool args masked.
 */
class TurnSpanTreeTest {

    private final CapturingSpanExporter exporter = new CapturingSpanExporter();
    private SdkTracerProvider provider;
    private Tracer tracer;
    private final AgentInvocationSpanRegistry registry = new AgentInvocationSpanRegistry();
    private final OpenInferenceSpans spans = new OpenInferenceSpans(true);
    private final UUID conversationId = UUID.randomUUID();
    private final UUID environmentId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        provider = SdkTracerProvider.builder()
                .setSampler(new PlatformSampler(true, null))
                .addSpanProcessor(new PlatformSpanProcessor(List.of(SimpleSpanProcessor.create(exporter)), null))
                .build();
        tracer = provider.get("test");
        OpenInferenceTracing.install(tracer, spans);
    }

    @AfterEach
    void tearDown() {
        OpenInferenceTracing.install(io.opentelemetry.api.OpenTelemetry.noop().getTracer("x"), new OpenInferenceSpans(true));
        provider.close();
    }

    private static InvocationContext invocation(String id) {
        InvocationContext ctx = mock(InvocationContext.class);
        when(ctx.invocationId()).thenReturn(UUID.nameUUIDFromBytes(id.getBytes()));
        return ctx;
    }

    private static AiServiceStartedEvent started(InvocationContext ctx, String text) {
        AiServiceStartedEvent event = mock(AiServiceStartedEvent.class);
        when(event.invocationContext()).thenReturn(ctx);
        when(event.userMessage()).thenReturn(UserMessage.from(text));
        when(event.systemMessage()).thenReturn(Optional.empty());
        return event;
    }

    private static AiServiceCompletedEvent completed(InvocationContext ctx, String result) {
        AiServiceCompletedEvent event = mock(AiServiceCompletedEvent.class);
        when(event.invocationContext()).thenReturn(ctx);
        when(event.result()).thenReturn((Optional) Optional.of(result));
        return event;
    }

    private void llmCall(ChatModelListener listener, String model) {
        ChatRequest req = ChatRequest.builder().modelName(model).messages(List.of(UserMessage.from("q"))).build();
        listener.onRequest(new ChatModelRequestContext(req, ModelProvider.OLLAMA, new HashMap<>()));
        listener.onResponse(new ChatModelResponseContext(
                ChatResponse.builder().aiMessage(AiMessage.from("a")).build(), req, ModelProvider.OLLAMA, new HashMap<>()));
    }

    @Test
    void oneTracePerTurnWithNestedRetrieverToolAndSubagent() {
        AgentInvocationStartedListener startedListener = new AgentInvocationStartedListener(registry, tracer, spans, null);
        AgentInvocationCompletedListener completedListener = new AgentInvocationCompletedListener(registry, spans);
        ChatModelListener llm = new TracingChatModelListener(tracer, registry, spans).forConversation(conversationId);
        ToolSecretParamRegistry secretParams = new ToolSecretParamRegistry();
        secretParams.register("delegate_to_billing", Set.of("apiToken"));
        ToolSpanDecorator decorator = new ToolSpanDecorator(tracer, registry, spans, secretParams);

        InvocationContext parentCtx = invocation("parent");
        registry.setStartingInvocation(new AgentInvocationSpanRegistry.StartingInvocation(
                conversationId, environmentId, UUID.randomUUID(), "oracle"));
        startedListener.onEvent(started(parentCtx, "Hi, what's my bill?"));

        // RAG lookup on the request thread
        ContentRetriever kb = query -> List.of(Content.from(
                TextSegment.from("Invoices are due monthly.", Metadata.from("file", "billing.md")),
                Map.of(ContentMetadata.SCORE, 0.87, ContentMetadata.EMBEDDING_ID, "emb-1")));
        ContentRetriever traced = new TracingContentRetriever(kb, "billing-kb", UUID.randomUUID(), registry, conversationId);
        traced.retrieve(Query.from("bill"));

        llmCall(llm, "parent-model-1");

        // delegate_to_billing tool → child agent invocation inside the tool call
        InvocationContext childCtx = invocation("child");
        ToolExecutor delegate = new ToolExecutor() {
            @Override
            public String execute(ToolExecutionRequest request, Object memoryId) {
                registry.setStartingInvocation(new AgentInvocationSpanRegistry.StartingInvocation(
                        conversationId, environmentId, UUID.randomUUID(), "billing"));
                startedListener.onEvent(started(childCtx, "look up the bill"));
                llmCall(llm, "child-model");
                completedListener.onEvent(completed(childCtx, "42 CHF"));
                return "42 CHF";
            }
        };
        ToolSpecification spec = ToolSpecification.builder().name("delegate_to_billing").description("Billing agent")
                .parameters(JsonObjectSchema.builder().addStringProperty("task").addStringProperty("apiToken").build()).build();
        decorator.decorate(spec, delegate, conversationId).executeWithContext(
                ToolExecutionRequest.builder().id("call_9").name("delegate_to_billing")
                        .arguments("{\"task\":\"bill\",\"apiToken\":\"tok-test-123456-not-real\"}").build(), parentCtx);

        llmCall(llm, "parent-model-2");
        completedListener.onEvent(completed(parentCtx, "Your bill is 42 CHF."));

        SpanData root = exporter.named("agent oracle");
        SpanData retriever = exporter.named("retrieve billing-kb");
        SpanData tool = exporter.named("delegate_to_billing");
        SpanData child = exporter.named("agent billing");
        SpanData childLlm = exporter.named("child-model");

        assertEquals(1, exporter.spans.stream().map(SpanData::getTraceId).distinct().count(), "one trace per turn");
        assertFalse(root.getParentSpanContext().isValid());
        assertEquals("AGENT", str(root, "openinference.span.kind"));
        assertEquals("oracle", str(root, "agent.name"));
        assertEquals(environmentId.toString(), str(root, "platform.environment_id"));
        assertEquals("Hi, what's my bill?", str(root, "input.value"));
        assertEquals("Your bill is 42 CHF.", str(root, "output.value"));

        assertEquals(root.getSpanId(), retriever.getParentSpanId());
        assertEquals("RETRIEVER", str(retriever, "openinference.span.kind"));
        assertEquals("bill", str(retriever, "input.value"));
        assertEquals("Invoices are due monthly.", str(retriever, "retrieval.documents.0.document.content"));
        assertEquals("emb-1", str(retriever, "retrieval.documents.0.document.id"));
        assertEquals(0.87, retriever.getAttributes().get(io.opentelemetry.api.common.AttributeKey.doubleKey("retrieval.documents.0.document.score")));
        assertTrue(str(retriever, "retrieval.documents.0.document.metadata").contains("billing.md"));

        assertEquals(root.getSpanId(), exporter.named("parent-model-1").getParentSpanId());
        assertEquals(root.getSpanId(), exporter.named("parent-model-2").getParentSpanId());

        assertEquals(root.getSpanId(), tool.getParentSpanId());
        assertEquals("TOOL", str(tool, "openinference.span.kind"));
        assertEquals("delegate_to_billing", str(tool, "tool.name"));
        assertEquals("Billing agent", str(tool, "tool.description"));
        assertTrue(str(tool, "tool.parameters").contains("\"task\""));
        assertEquals("42 CHF", str(tool, "output.value"));
        assertFalse(str(tool, "input.value").contains("tok-test-123456-not-real"), "SECRET-bound argument must be masked");
        assertTrue(str(tool, "input.value").contains("[secret]"));

        assertEquals(tool.getSpanId(), child.getParentSpanId(), "subagent nests under its delegate_to_* TOOL span");
        assertEquals(child.getSpanId(), childLlm.getParentSpanId());

        for (SpanData span : exporter.spans) {
            assertEquals(conversationId.toString(), str(span, "session.id"), "session.id on " + span.getName());
            assertEquals(environmentId.toString(), str(span, "platform.environment_id"), span.getName());
        }
    }
}
