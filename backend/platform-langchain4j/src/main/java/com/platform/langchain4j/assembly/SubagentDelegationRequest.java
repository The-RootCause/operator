package com.platform.langchain4j.assembly;

import com.platform.langchain4j.ExecutionContext;

import java.util.UUID;

/**
 * What a {@code DelegatingSubagentTool} hands to the caller-supplied {@code subagentDelegate}
 * function to resolve and assemble a child agent: which child, and the already depth/cycle-checked
 * {@link ExecutionContext} to thread into that child's own assembly (so a grandchild delegation
 * from within the child is checked against the right depth, not depth 0 again).
 */
public record SubagentDelegationRequest(UUID childAgentId, ExecutionContext executionContext) {
}
