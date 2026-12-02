package com.platform.langchain4j.observability;

import com.platform.langchain4j.observability.export.ProjectDestinationRouter;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.observability.api.listener.AiServiceStartedListener;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.*;

/**
 * Opens an OpenInference {@code AGENT} span for one full {@code AiServices} invocation (a chat turn
 * or a delegated subagent's run, including every LLM/tool call it makes). A top-level turn's span is
 * the trace root and carries the routing attributes ({@code platform.project_id},
 * {@code platform.environment_id}) plus {@code session.id} (= conversation id), which
 * {@code PlatformSpanProcessor} copies onto every descendant.
 */
@Component
public class AgentInvocationStartedListener implements AiServiceStartedListener {

    private static final String SPAN_NAME = "agent.invoke";

    private final AgentInvocationSpanRegistry registry;
    private final Tracer tracer;
    private final OpenInferenceSpans spans;
    private final ObjectProvider<ProjectDestinationRouter> router;

    public AgentInvocationStartedListener(AgentInvocationSpanRegistry registry, Tracer tracer, OpenInferenceSpans spans,
                                          ObjectProvider<ProjectDestinationRouter> router) {
        this.registry = registry;
        this.tracer = tracer;
        this.spans = spans;
        this.router = router;
    }

    @Override
    public void onEvent(AiServiceStartedEvent event) {
        // The delegation-boundary fix: don't trust ambient Context.current() here. LangChain4j's
        // streaming pipeline hops onto a Reactor boundedElastic thread before a tool call (including
        // delegate_to_*) runs, so for a delegated child the ambient context is already empty. A child
        // shares its parent's conversationId (AgentAssemblerImpl's Assistant wrapper stashes it in a
        // same-thread ThreadLocal immediately before calling the real Assistant.chat(...); this event
        // fires synchronously inside that call), so the parent is looked up explicitly via the
        // registry's per-conversation stack.
        AgentInvocationSpanRegistry.StartingInvocation starting = registry.consumeStartingInvocation();
        UUID conversationId = starting != null ? starting.conversationId() : null;
        Context explicitParentContext = conversationId != null ? registry.parentContextForConversation(conversationId) : null;
        Context parentContext = explicitParentContext != null ? explicitParentContext : Context.current();
        boolean root = !Span.fromContext(parentContext).getSpanContext().isValid();

        String agentName = starting != null && starting.agentName() != null ? starting.agentName() : null;
        SpanBuilder builder = tracer.spanBuilder(agentName != null ? "agent " + agentName : SPAN_NAME)
                .setParent(parentContext)
                .setSpanKind(SpanKind.INTERNAL);
        UUID environmentId = starting != null ? starting.environmentId() : null;
        Optional<UUID> projectId = Optional.empty();
        if (root && environmentId != null) {
            // On the builder (not the span) so PlatformSampler can see them when deciding.
            builder.setAttribute(PLATFORM_ENVIRONMENT_ID_KEY, environmentId.toString());
            ProjectDestinationRouter r = router == null ? null : router.getIfAvailable();
            projectId = r == null ? Optional.empty() : r.projectIdForEnvironment(environmentId);
            projectId.ifPresent(id -> builder.setAttribute(PLATFORM_PROJECT_ID_KEY, id.toString()));
        }
        if (root && conversationId != null) {
            builder.setAttribute(SESSION_ID_KEY, conversationId.toString());
            String userId = registry.userForConversation(conversationId);
            if (userId != null) {
                builder.setAttribute(USER_ID_KEY, userId);
            }
        }
        Span span = builder.startSpan();

        if (span.isRecording()) {
            spans.kind(span, KIND_AGENT);
            if (agentName != null) {
                span.setAttribute(AGENT_NAME, agentName);
                span.setAttribute(AttributeKey.stringArrayKey(TAG_TAGS), List.of("agent:" + agentName));
            }
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (starting != null && starting.agentId() != null) {
                metadata.put("agent_id", starting.agentId().toString());
            }
            if (environmentId != null) {
                metadata.put("environment_id", environmentId.toString());
            }
            projectId.ifPresent(id -> metadata.put("project_id", id.toString()));
            metadata.put("delegated", !root);
            metadata.put("invocation_id", event.invocationContext().invocationId().toString());
            spans.metadata(span, metadata);

            if (spans.captureContent()) {
                String userText = OpenInferenceSpans.contentOf(event.userMessage());
                spans.input(span, userText, OpenInferenceSpans.mimeOf(userText));
                List<ChatMessage> messages = new ArrayList<>();
                event.systemMessage().ifPresent(messages::add);
                messages.add(event.userMessage());
                spans.messages(span, LLM_INPUT_MESSAGES, messages);
            }
        }

        Context spanContext = parentContext.with(span);
        // Deliberately NOT spanContext.makeCurrent(): the invocation's completed/error callback runs
        // on a different thread (the streaming HTTP client's), so a Scope opened here would be
        // closed on the wrong thread and the pooled request thread would keep this span as its
        // ambient context forever, nesting the next unrelated conversation under it.
        // Every consumer resolves the parent explicitly through the registry instead.
        registry.put(event.invocationContext().invocationId().toString(), span, spanContext, Scope.noop(), conversationId);
    }
}
