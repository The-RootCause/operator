package com.platform.langchain4j.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.*;

/**
 * Wraps every tool an assembled agent can call (granted HTTP/JS/MCP/bean tools, {@code delegate_to_*}
 * subagent tools, built-ins) so each call is an OpenInference {@code TOOL} span covering the real
 * execution time: {@code tool.name}/{@code tool.description}/{@code tool.parameters} (the JSON
 * schema), {@code input.value} (the model's arguments, with {@code SECRET}-bound parameter values
 * masked via {@link ToolSecretParamRegistry}) and {@code output.value} (the result string, already
 * passed through {@code SecretRedactingToolExecutor} for granted tools).
 *
 * <p>Parented on the calling invocation's AGENT span, looked up by
 * {@link InvocationContext#invocationId()} (no ambient context: tools run on LangChain4j's executor
 * threads). While the tool runs, its span is pushed onto the conversation's stack in
 * {@link AgentInvocationSpanRegistry}, so a delegated child's AGENT span nests under the
 * {@code delegate_to_*} TOOL span: one trace per turn, AGENT → TOOL → AGENT → LLM/TOOL...
 */
@Component
public class ToolSpanDecorator {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MASK = "[secret]";

    private final Tracer tracer;
    private final AgentInvocationSpanRegistry registry;
    private final OpenInferenceSpans spans;
    private final ToolSecretParamRegistry secretParams;

    public ToolSpanDecorator(Tracer tracer, AgentInvocationSpanRegistry registry, OpenInferenceSpans spans,
                             ToolSecretParamRegistry secretParams) {
        this.tracer = tracer;
        this.registry = registry;
        this.spans = spans;
        this.secretParams = secretParams;
    }

    public ToolExecutor decorate(ToolSpecification specification, ToolExecutor delegate, UUID conversationId) {
        return new Traced(specification, delegate, conversationId);
    }

    /** {@code arguments} with the values of {@code secretNames} replaced by a mask (top-level keys). */
    static String maskSecretArguments(String arguments, Set<String> secretNames) {
        if (arguments == null || secretNames == null || secretNames.isEmpty()) {
            return arguments;
        }
        try {
            JsonNode node = JSON.readTree(arguments);
            if (!(node instanceof ObjectNode object)) {
                return arguments;
            }
            boolean changed = false;
            for (String name : secretNames) {
                if (object.has(name)) {
                    object.put(name, MASK);
                    changed = true;
                }
            }
            return changed ? JSON.writeValueAsString(object) : arguments;
        } catch (Exception e) {
            return arguments;
        }
    }

    private final class Traced implements ToolExecutor {
        private final ToolSpecification specification;
        private final ToolExecutor delegate;
        private final UUID conversationId;

        Traced(ToolSpecification specification, ToolExecutor delegate, UUID conversationId) {
            this.specification = specification;
            this.delegate = delegate;
            this.conversationId = conversationId;
        }

        @Override
        public String execute(ToolExecutionRequest request, Object memoryId) {
            return run(request, null, () -> delegate.execute(request, memoryId));
        }

        @Override
        public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext invocationContext) {
            ToolExecutionResult[] holder = new ToolExecutionResult[1];
            run(request, invocationContext, () -> {
                holder[0] = delegate.executeWithContext(request, invocationContext);
                return holder[0] == null ? null : holder[0].resultText();
            });
            return holder[0];
        }

        private String run(ToolExecutionRequest request, InvocationContext invocationContext,
                           Supplier<String> call) {
            AgentInvocationSpanRegistry.ActiveSpan parent = invocationContext == null || invocationContext.invocationId() == null
                    ? null : registry.get(invocationContext.invocationId().toString());
            Context parentContext = parent != null ? parent.context()
                    : conversationId != null && registry.parentContextForConversation(conversationId) != null
                    ? registry.parentContextForConversation(conversationId) : Context.current();
            String toolName = request.name() != null ? request.name() : specification.name();
            Span span = tracer.spanBuilder(toolName).setParent(parentContext).setSpanKind(SpanKind.INTERNAL).startSpan();
            if (span.isRecording()) {
                spans.kind(span, KIND_TOOL);
                span.setAttribute(TOOL_NAME, toolName);
                if (specification.description() != null) {
                    span.setAttribute(TOOL_DESCRIPTION, specification.description());
                }
                if (specification.parameters() != null) {
                    Object params = OpenInferenceSpans.toolSchema(specification).get("function") instanceof Map<?, ?> f
                            ? f.get("parameters") : null;
                    if (params != null) {
                        span.setAttribute(TOOL_PARAMETERS, OpenInferenceSpans.json(params));
                    }
                }
                if (request.id() != null) {
                    span.setAttribute("tool.id", request.id());
                }
                String args = maskSecretArguments(request.arguments(), secretParams == null ? Set.of() : secretParams.secretParamNamesFor(toolName));
                spans.input(span, args, OpenInferenceSpans.mimeOf(args));
            }
            String stackKey = "tool:" + UUID.randomUUID();
            Context toolContext = parentContext.with(span);
            if (conversationId != null) {
                registry.put(stackKey, span, toolContext, Scope.noop(), conversationId);
            }
            try (Scope ignored = toolContext.makeCurrent()) {
                String result = call.get();
                spans.output(span, result, OpenInferenceSpans.mimeOf(result));
                span.setStatus(StatusCode.OK);
                return result;
            } catch (RuntimeException e) {
                span.recordException(e);
                span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
                throw e;
            } finally {
                if (conversationId != null) {
                    registry.remove(stackKey);
                }
                span.end();
            }
        }
    }
}
