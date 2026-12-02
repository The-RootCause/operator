package com.platform.langchain4j.guard;

import dev.langchain4j.service.tool.ToolExecutor;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Wraps a {@link ToolExecutor} so that the grant is re-checked at call time, not just when the
 * tool was offered to the model. Defense in depth: a tool that was granted when the agent was
 * assembled at the start of a conversation shouldn't still be callable if the grant was revoked
 * mid-conversation (long-lived {@code ChatMemory}/streaming turns can outlive a single grant
 * check).
 */
@Component
public class ToolAccessGuard {

    public ToolExecutor wrap(UUID toolId, ToolExecutor delegate, ToolAccessContext context) {
        return (request, memoryId) -> {
            if (!context.grantedToolIds().contains(toolId)) {
                throw new IllegalStateException(
                        "Tool '" + request.name() + "' (id " + toolId + ") is not granted to agent "
                                + context.agentId() + " — the grant may have been revoked mid-conversation");
            }
            return delegate.execute(request, memoryId);
        };
    }
}
