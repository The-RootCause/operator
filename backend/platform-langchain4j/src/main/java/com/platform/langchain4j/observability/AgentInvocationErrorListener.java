package com.platform.langchain4j.observability;

import dev.langchain4j.observability.api.event.AiServiceErrorEvent;
import dev.langchain4j.observability.api.listener.AiServiceErrorListener;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import org.springframework.stereotype.Component;

/**
 * Closes the AGENT-kind span {@link AgentInvocationStartedListener} opened, recording the failure,
 * when the whole {@code AiServices} invocation errors out. Mirrors OpenInference's
 * {@code LangChain4jAiServiceErrorListener} (simplified: this platform's {@link TracingChatModelListener}
 * already closes the LLM-level span on error, so this listener only needs to close the
 * agent-level span, not a separate LLM span).
 */
@Component
public class AgentInvocationErrorListener implements AiServiceErrorListener {

    private final AgentInvocationSpanRegistry registry;

    public AgentInvocationErrorListener(AgentInvocationSpanRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void onEvent(AiServiceErrorEvent event) {
        AgentInvocationSpanRegistry.ActiveSpan active =
                registry.remove(event.invocationContext().invocationId().toString());
        if (active == null) {
            return;
        }
        Span span = active.span();
        try {
            span.recordException(event.error());
            span.setStatus(StatusCode.ERROR, String.valueOf(event.error().getMessage()));
        } finally {
            span.end();
            // See AgentInvocationCompletedListener's matching comment: closes the Scope opened by
            // AgentInvocationStartedListener for this invocation's whole lifetime.
            active.scope().close();
        }
    }
}
