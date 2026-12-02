package com.platform.langchain4j.assembly;

import org.slf4j.Logger;

/**
 * Shared error-to-LLM sanitization for the {@code ToolExecutor} implementations in this package.
 *
 * <p>Per docs.langchain4j.dev/tutorials/tools' guidance on tool execution error handling: the
 * default behavior of sending a caught exception's {@code getMessage()} straight back to the model
 * "risk[s] leaking internal application data: stack traces, file paths, credentials... PII from
 * error messages" — a real risk here specifically, since these executors wrap outbound calls (HTTP
 * endpoints, MCP servers, arbitrary Spring beans) whose exception messages can easily contain
 * exactly that (a connection string, an internal hostname, a validation message that echoes back a
 * caller-supplied value). LangChain4j 1.20's recommended fix is a builder-level {@code
 * ToolExecutionErrorHandler}, but that's configured on {@code AiServices.builder()} in {@code
 * AgentAssembler} — out of this class's scope — so each {@code ToolExecutor} here applies the same
 * principle itself: log the real exception (for operators to debug against), return only a generic,
 * categorized message to the model (enough for it to know the call failed and roughly why, not
 * enough to leak anything sensitive).
 *
 * <p>The class itself is {@code public} — {@code platform-application}'s {@code
 * ToolCallHistoryQueryService} needs to see {@link #ERROR_PREFIX} to classify a persisted trace's
 * result as success/failure without a schema change (see that class's javadoc: {@code
 * agent_execution_traces.error} is never actually populated for a {@code TOOL_CALL} row — a failed
 * call is sanitized into this prefixed message instead) — but {@link #sanitize} itself stays
 * package-private; nothing outside this package should be constructing sanitized messages, only
 * recognizing ones that already exist. {@code DelegatingSubagentTool}'s own generic delegation-
 * failure message ({@code "Error: delegation to subagent '<slug>' failed."}) independently starts
 * with the same prefix, so the same classification covers {@code DELEGATION} spans too, for free.
 */
public final class ToolExecutionErrors {

    /**
     * Every message {@link #sanitize} returns starts with exactly this — the one stable,
     * already-shipped signal a caller outside this package can check to tell a tool call's
     * persisted result apart as a failure without re-deriving the exact sanitized message format.
     */
    public static final String ERROR_PREFIX = "Error: ";

    private ToolExecutionErrors() {
    }

    static String sanitize(Logger log, String toolKind, String toolSlug, Exception e) {
        log.warn("{} tool '{}' execution failed: {}", toolKind, toolSlug, e.toString(), e);
        return ERROR_PREFIX + toolKind + " tool '" + toolSlug + "' failed to execute ("
                + e.getClass().getSimpleName() + "). See server logs for details.";
    }
}
