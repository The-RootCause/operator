package com.platform.langchain4j.observability;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Covers the delegation-boundary trace-nesting fix's core data structure: the per-conversation
 * "which invocation is currently on top" stack, and the same-thread ThreadLocal hand-off it's paired
 * with. See {@link AgentInvocationSpanRegistry}'s javadoc for the full story of why ambient
 * {@code Context.current()} alone isn't enough here.
 */
class AgentInvocationSpanRegistryTest {

    private final AgentInvocationSpanRegistry registry = new AgentInvocationSpanRegistry();

    @Test
    void parentContextForConversation_isNullWhenNothingStarted() {
        assertNull(registry.parentContextForConversation(UUID.randomUUID()));
    }

    @Test
    void parentContextForConversation_findsTheStartedInvocationForThatConversation() {
        UUID conversationId = UUID.randomUUID();
        Context parentContext = fakeSpanContext("parent");
        registry.put("parent-invocation", Span.fromContext(parentContext), parentContext, Scope.noop(), conversationId);

        assertSame(parentContext, registry.parentContextForConversation(conversationId));
    }

    @Test
    void parentContextForConversation_returnsTheMostRecentlyStartedInvocation_notTheFirst() {
        // Simulates a delegated child starting while its parent's own invocation is still open --
        // the exact scenario DelegatingSubagentTool's synchronous, blocking delegation produces.
        UUID conversationId = UUID.randomUUID();
        Context parentContext = fakeSpanContext("parent");
        Context childContext = fakeSpanContext("child");
        registry.put("parent-invocation", Span.fromContext(parentContext), parentContext, Scope.noop(), conversationId);
        registry.put("child-invocation", Span.fromContext(childContext), childContext, Scope.noop(), conversationId);

        assertSame(childContext, registry.parentContextForConversation(conversationId));
    }

    @Test
    void remove_popsBackToTheEnclosingInvocation() {
        UUID conversationId = UUID.randomUUID();
        Context parentContext = fakeSpanContext("parent");
        Context childContext = fakeSpanContext("child");
        registry.put("parent-invocation", Span.fromContext(parentContext), parentContext, Scope.noop(), conversationId);
        registry.put("child-invocation", Span.fromContext(childContext), childContext, Scope.noop(), conversationId);

        registry.remove("child-invocation");

        assertSame(parentContext, registry.parentContextForConversation(conversationId));
    }

    @Test
    void remove_clearsTheConversationEntirelyOnceEverythingIsPopped() {
        UUID conversationId = UUID.randomUUID();
        Context parentContext = fakeSpanContext("parent");
        registry.put("parent-invocation", Span.fromContext(parentContext), parentContext, Scope.noop(), conversationId);

        registry.remove("parent-invocation");

        assertNull(registry.parentContextForConversation(conversationId));
    }

    @Test
    void remove_stillWorksByInvocationIdWhenConversationIdIsNull() {
        // The pre-existing, non-delegation lookup path (used by ToolSpanDecorator
        // and the completed/error listeners) must keep working unchanged when no conversationId is
        // available at all (e.g. a standalone test-run assembly).
        Context context = fakeSpanContext("standalone");
        registry.put("standalone-invocation", Span.fromContext(context), context, Scope.noop(), null);

        AgentInvocationSpanRegistry.ActiveSpan active = registry.get("standalone-invocation");

        assertSame(context, active.context());
        assertEquals(context, registry.remove("standalone-invocation").context());
        assertNull(registry.get("standalone-invocation"));
    }

    @Test
    void consumeStartingConversationId_isGetAndClear() {
        UUID conversationId = UUID.randomUUID();
        registry.setStartingConversationId(conversationId);

        assertSame(conversationId, registry.consumeStartingConversationId());
        // Consumed exactly once -- a second read (e.g. some other invocation starting on the same
        // thread later without the wrapper setting it again) must not see a stale value.
        assertNull(registry.consumeStartingConversationId());
    }

    @Test
    void consumeStartingConversationId_isNullWhenNeverSet() {
        assertNull(registry.consumeStartingConversationId());
    }

    private static Context fakeSpanContext(String seed) {
        String traceId = String.format("%032x", seed.hashCode() & 0xffffffffL);
        String spanId = String.format("%016x", seed.hashCode() & 0xffffffffL);
        SpanContext spanContext = SpanContext.create(traceId, spanId, TraceFlags.getSampled(), TraceState.getDefault());
        return Context.root().with(Span.wrap(spanContext));
    }
}
