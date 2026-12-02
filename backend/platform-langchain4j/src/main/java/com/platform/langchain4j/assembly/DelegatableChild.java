package com.platform.langchain4j.assembly;

import com.platform.domain.Agent;
import com.platform.domain.SubagentEdge;

/**
 * A child agent this agent may expose as a delegation tool, bundled with the edge's ACL booleans.
 * Not part of the original spec's {@code AssemblyRequest} literal field list — added because
 * {@code DelegatingSubagentTool} needs both the child's {@code slug}/{@code name} (for tool naming
 * and description) and its {@link SubagentEdge} (for the {@code canDelegate}/{@code canReadOutput}/
 * {@code isVisible} checks), and a bare {@code Function<UUID, Object>} can't carry either.
 */
public record DelegatableChild(Agent agent, SubagentEdge edge) {
}
