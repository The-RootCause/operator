package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.langchain4j.variables.SecretRedactor;
import com.platform.langchain4j.variables.ToolVariablesPort;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.service.tool.ToolExecutor;

import java.util.UUID;

/**
 * Outermost tool-kind-independent wrapper (just inside {@code ToolAccessGuard}) that runs the tool —
 * including {@link ParamBindingToolExecutor}'s binding resolution — with real secret values, then
 * passes the returned result string through {@link SecretRedactor} before LangChain4j sees it.
 * Because LangChain4j hands that one string to the model, to {@code onToolExecuted} (→ the
 * {@code tool_call.end} SSE event, tool-call history, the conversation timeline) and to
 * the TOOL span ({@code ToolSpanDecorator}), redacting here covers every sink
 * at once. The redactor is built per call, so a secret rotated mid-conversation is still
 * caught. A thrown exception's message is redacted too (LangChain4j's default error handler sends
 * {@code getMessage()} to the model); the original exception is deliberately not chained since its
 * message/stack could carry the secret.
 */
final class SecretRedactingToolExecutor implements ToolExecutor {

    private final ToolExecutor delegate;
    private final ToolVariablesPort variablesPort;
    private final UUID environmentId;
    private final JsonNode paramBindings;

    SecretRedactingToolExecutor(
            ToolExecutor delegate, ToolVariablesPort variablesPort, UUID environmentId, JsonNode paramBindings) {
        this.delegate = delegate;
        this.variablesPort = variablesPort;
        this.environmentId = environmentId;
        this.paramBindings = paramBindings;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        String result;
        try {
            result = delegate.execute(request, memoryId);
        } catch (RuntimeException e) {
            SecretRedactor redactor = redactor();
            if (redactor.isEmpty()) {
                throw e;
            }
            // Re-thrown unchained even when the top-level message is clean: an error handler may
            // fall back to a cause's message, which can still carry the secret.
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw new IllegalStateException(redactor.redact(message));
        }
        return redactor().redact(result);
    }

    private SecretRedactor redactor() {
        return SecretRedactor.forToolCall(variablesPort, environmentId, paramBindings);
    }
}
