package com.platform.langchain4j.assembly;

import java.util.List;

/**
 * The rich, never-throwing result of one {@link TestableToolExecutor#runForTest} call — everything
 * {@code com.platform.application.tool.ToolTestRunService} needs to build a
 * {@code POST /api/v1/tools/test-run} response, before it gets flattened down to the single
 * sanitized {@code String} a real {@code ToolExecutor.execute} call returns to the model.
 *
 * @param success      whether the tool call completed without error
 * @param output       the tool's return value (JS: the script's completion/{@code main(...)} return
 *                     value; HTTP: the response body, parsed as JSON when possible, else the raw
 *                     string) — {@code null} when {@code success} is {@code false}
 * @param consoleLogs  {@code console.log/.warn/.error} entries captured during execution (always
 *                     empty for an HTTP tool)
 * @param errorMessage a human-readable (not raw-exception, but not the fully generic
 *                     {@code ToolExecutionErrors}-sanitized string either — the caller is the
 *                     tool's own author, debugging their own draft tool) failure description;
 *                     {@code null} when {@code success} is {@code true}
 */
public record ToolTestOutcome(boolean success, Object output, List<JsConsoleEntry> consoleLogs, String errorMessage) {

    public static ToolTestOutcome success(Object output, List<JsConsoleEntry> consoleLogs) {
        return new ToolTestOutcome(true, output, consoleLogs, null);
    }

    public static ToolTestOutcome failure(String errorMessage, List<JsConsoleEntry> consoleLogs) {
        return new ToolTestOutcome(false, null, consoleLogs, errorMessage);
    }
}
