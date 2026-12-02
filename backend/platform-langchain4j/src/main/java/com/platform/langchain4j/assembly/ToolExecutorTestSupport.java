package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Tool;
import com.platform.langchain4j.variables.ToolVariablesPort;

import java.util.UUID;

/**
 * The one public seam into this package's otherwise package-private {@code HttpToolExecutor}/
 * {@code JsSandboxToolExecutor} — {@code com.platform.application.tool.ToolTestRunService} (the
 * {@code POST /api/v1/tools/test-run} backing service) needs to construct one directly from a
 * draft, never-persisted {@link Tool}, which {@link ToolSpecFactory} (the normal way a {@code
 * ToolExecutor} gets built) doesn't support — it always wraps the result with {@code
 * ToolAccessGuard}, which makes no sense for a tool that was never granted to any agent in the
 * first place.
 */
public final class ToolExecutorTestSupport {

    private ToolExecutorTestSupport() {
    }

    /**
     * @throws IllegalArgumentException if {@code tool.kind()} isn't {@code HTTP} or {@code
     *                                   JAVASCRIPT} — the only two kinds a test-run is meaningful for.
     */
    public static TestableToolExecutor executorFor(
            Tool tool, ObjectMapper objectMapper, ToolVariablesPort variablesPort, UUID conversationId) {
        return switch (tool.kind()) {
            case HTTP -> new HttpToolExecutor(tool, objectMapper, variablesPort, conversationId);
            case JAVASCRIPT -> new JsSandboxToolExecutor(tool, objectMapper, variablesPort, conversationId);
            default -> throw new IllegalArgumentException(
                    "Tool kind " + tool.kind() + " is not testable via ToolExecutorTestSupport (only HTTP and JAVASCRIPT are)");
        };
    }
}
