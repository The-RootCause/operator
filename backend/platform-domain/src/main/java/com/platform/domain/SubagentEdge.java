package com.platform.domain;

import java.util.UUID;

/**
 * A directed edge in an agent's subagent hierarchy, carrying the independent access-control
 * booleans that gate delegation: an agent can be a visible-but-not-delegable child, a delegable
 * child whose output the parent may not read, etc.
 *
 * @param entryCondition natural-language description of WHEN the parent should delegate to this
 *                        child — surfaced to the LLM as part of the delegation tool's description
 *                        (see {@code DelegatingSubagentTool}). Nullable.
 * @param exitCondition  natural-language description of when the child's delegated task is
 *                        considered complete — folded into the task text handed to the child's
 *                        sub-conversation (see {@code DelegatingSubagentTool}). Nullable.
 */
public record SubagentEdge(
        UUID parentAgentId,
        UUID childAgentId,
        boolean canDelegate,
        boolean canReadOutput,
        boolean isVisible,
        String entryCondition,
        String exitCondition,
        /* DELEGATE (tool call returning output, the default) or TRANSFER (child becomes the active agent). */
        SubagentEdgeMode mode
) {
}
