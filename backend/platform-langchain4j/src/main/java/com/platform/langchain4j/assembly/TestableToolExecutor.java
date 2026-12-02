package com.platform.langchain4j.assembly;

import dev.langchain4j.service.tool.ToolExecutor;

/**
 * A {@link ToolExecutor} that can also report its outcome in full ({@link ToolTestOutcome}) rather
 * than just the single sanitized {@code String} the plain {@code ToolExecutor.execute} contract
 * returns to the model. {@code HttpToolExecutor} and {@code JsSandboxToolExecutor} both implement
 * this — it's what {@code com.platform.application.tool.ToolTestRunService} (the
 * {@code POST /api/v1/tools/test-run} backing service) calls directly, so a test-run gets real
 * success/failure + console logs instead of having to sniff an {@code "Error: ..."}-prefixed
 * string.
 */
public interface TestableToolExecutor extends ToolExecutor {

    /**
     * Runs the tool exactly like {@link ToolExecutor#execute}, given the same raw JSON arguments
     * string a {@code ToolExecutionRequest.arguments()} would carry, but never throws and never
     * collapses the result down to a single string — see {@link ToolTestOutcome}.
     */
    ToolTestOutcome runForTest(String argumentsJson);
}
