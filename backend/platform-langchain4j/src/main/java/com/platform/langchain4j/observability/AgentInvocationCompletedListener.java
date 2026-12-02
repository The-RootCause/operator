package com.platform.langchain4j.observability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.observability.api.event.AiServiceCompletedEvent;
import dev.langchain4j.observability.api.listener.AiServiceCompletedListener;
import dev.langchain4j.service.Result;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;


/**
 * Closes the AGENT-kind span {@link AgentInvocationStartedListener} opened, on successful
 * completion of the whole {@code AiServices} invocation.
 */
@Component
public class AgentInvocationCompletedListener implements AiServiceCompletedListener {

    private static final Logger log = LoggerFactory.getLogger(AgentInvocationCompletedListener.class);

    private final AgentInvocationSpanRegistry registry;
    private final OpenInferenceSpans spans;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AgentInvocationCompletedListener(AgentInvocationSpanRegistry registry, OpenInferenceSpans spans) {
        this.registry = registry;
        this.spans = spans;
    }

    @Override
    public void onEvent(AiServiceCompletedEvent event) {
        AgentInvocationSpanRegistry.ActiveSpan active =
                registry.remove(event.invocationContext().invocationId().toString());
        if (active == null) {
            return;
        }
        Span span = active.span();
        try {
            // output.value: the final text (text/plain), or JSON for a structured-output result.
            event.result().ifPresent(raw -> {
                // Streaming invocations complete with the aggregated ChatResponse; blocking ones
                // with the method's return value (String / Result<T> / a structured type).
                Object result = raw;
                if (raw instanceof ChatResponse chatResponse) {
                    result = chatResponse.aiMessage() != null ? chatResponse.aiMessage().text() : null;
                } else if (raw instanceof Result<?> r) {
                    result = r.content();
                }
                if (result == null) {
                    return;
                }
                if (result instanceof String text) {
                    spans.output(span, text, OpenInferenceSpans.mimeOf(text));
                    return;
                }
                try {
                    spans.output(span, objectMapper.writeValueAsString(result), OpenInferenceAttributes.MIME_JSON);
                } catch (JsonProcessingException e) {
                    spans.output(span, String.valueOf(result), OpenInferenceAttributes.MIME_TEXT);
                }
            });
            span.setStatus(StatusCode.OK);
        } finally {
            span.end();
            // Closes the Scope AgentInvocationStartedListener opened to keep this AGENT span
            // ambiently current for the whole invocation — must happen after the span itself is
            // done being used, and on the same thread it was opened on (see that class's javadoc).
            active.scope().close();
        }
    }
}
