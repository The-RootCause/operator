package com.platform.langchain4j.observability;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for trace parenting across threads:
 * <ol>
 *   <li>the LLM call after a tool result runs on another thread with no ambient OTel context, so
 *       its generation span became a separate root trace;</li>
 *   <li>{@code agent.invoke} opened an ambient {@code Scope} on the request thread that was closed
 *       on a different thread, so that pooled thread kept the span as its context and the next,
 *       unrelated conversation nested its own {@code agent.invoke} under it.</li>
 * </ol>
 */
class TraceParentingAcrossThreadsTest {

    private final List<SpanData> exported = new CopyOnWriteArrayList<>();
    private SdkTracerProvider tracerProvider;
    private Tracer tracer;
    private AgentInvocationSpanRegistry registry;
    private ExecutorService otherThread;

    @BeforeEach
    void setUp() {
        SpanExporter exporter = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                exported.addAll(spans);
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
        };
        tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        tracer = tracerProvider.get("test");
        registry = new AgentInvocationSpanRegistry();
        otherThread = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void tearDown() {
        otherThread.shutdownNow();
        tracerProvider.close();
    }

    private static ChatRequest request(String text) {
        return ChatRequest.builder().messages(List.of(UserMessage.from(text))).build();
    }

    private static ChatResponse response() {
        return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
    }

    private static void generate(ChatModelListener listener, String text) {
        ChatRequest req = request(text);
        listener.onRequest(new ChatModelRequestContext(req, ModelProvider.OLLAMA, new HashMap<>()));
        listener.onResponse(new ChatModelResponseContext(response(), req, ModelProvider.OLLAMA, new HashMap<>()));
    }

    private SpanData exportedNamed(String nameFragment) {
        return exported.stream().filter(s -> s.getName().equals(nameFragment)).findFirst().orElseThrow();
    }

    @Test
    void generationOnAnotherThreadIsParentedOnTheConversationsRunningInvocation() throws Exception {
        UUID conversationId = UUID.randomUUID();
        Span invocation = tracer.spanBuilder("agent.invoke").startSpan();
        Context invocationContext = Context.root().with(invocation);
        registry.put("inv-1", invocation, invocationContext, io.opentelemetry.context.Scope.noop(), conversationId);

        ChatModelListener listener = new TracingChatModelListener(tracer, registry, new com.platform.langchain4j.observability.OpenInferenceSpans(true)).forConversation(conversationId);
        // Post-tool-result LLM call: different thread, empty ambient context.
        otherThread.submit(() -> {
            assertFalse(Span.current().getSpanContext().isValid());
            generate(listener, "after tool");
        }).get();
        invocation.end();

        SpanData generation = exported.stream().filter(s -> !s.getName().equals("agent.invoke")).findFirst().orElseThrow();
        assertEquals(invocation.getSpanContext().getTraceId(), generation.getTraceId());
        assertEquals(invocation.getSpanContext().getSpanId(), generation.getParentSpanId());
    }

    @Test
    void startedListenerLeavesNoAmbientContextBehindOnTheCallingThread() throws Exception {
        AgentInvocationStartedListener started = new AgentInvocationStartedListener(registry, tracer, new com.platform.langchain4j.observability.OpenInferenceSpans(true), null);
        AgentInvocationCompletedListener completed = new AgentInvocationCompletedListener(registry, new com.platform.langchain4j.observability.OpenInferenceSpans(true));
        UUID invocationId = UUID.randomUUID();
        InvocationContext invocationContext = mock(InvocationContext.class);
        when(invocationContext.invocationId()).thenReturn(invocationId);

        UUID conversationId = UUID.randomUUID();
        registry.setStartingConversationId(conversationId);
        started.onEvent(AiServiceStartedEvent.builder()
                .invocationContext(invocationContext)
                .userMessage(UserMessage.from("hi"))
                .build());
        registry.clearStartingConversationId();

        // The invocation is still running, yet the request thread must not carry its span ambiently:
        // its completion callback fires on another thread and could never restore this one.
        assertFalse(Span.current().getSpanContext().isValid(),
                "agent.invoke leaked into the calling thread's ambient context");

        otherThread.submit(() -> completed.onEvent(
                dev.langchain4j.observability.api.event.AiServiceCompletedEvent.builder()
                        .invocationContext(invocationContext).build())).get();

        // A second, unrelated turn on the same thread starts its own root trace.
        UUID secondInvocationId = UUID.randomUUID();
        InvocationContext second = mock(InvocationContext.class);
        when(second.invocationId()).thenReturn(secondInvocationId);
        registry.setStartingConversationId(UUID.randomUUID());
        started.onEvent(AiServiceStartedEvent.builder().invocationContext(second).userMessage(UserMessage.from("again")).build());
        registry.clearStartingConversationId();
        completed.onEvent(dev.langchain4j.observability.api.event.AiServiceCompletedEvent.builder().invocationContext(second).build());

        List<SpanData> invocations = exported.stream().filter(s -> s.getName().equals("agent.invoke")).toList();
        assertEquals(2, invocations.size());
        for (SpanData span : invocations) {
            assertFalse(span.getParentSpanContext().isValid(), "each top-level turn must be its own root trace");
        }
    }
}
