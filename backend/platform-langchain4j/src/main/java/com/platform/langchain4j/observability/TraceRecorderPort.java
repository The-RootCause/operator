package com.platform.langchain4j.observability;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * Lets {@code DelegatingSubagentTool} (this module, no persistence access — see root
 * {@code CLAUDE.md}'s "cross-cutting gotchas") record a real {@code agent_execution_traces} row for
 * a delegated child agent's OWN tool/delegation calls, the same "define the port here, implement it
 * in {@code platform-application}" inversion this module already uses for {@code ToolVariablesPort}.
 *
 * <p><b>The gap this closes</b>: {@code ChatExecutionService.streamTurn}'s {@code beforeToolExecution
 * }/{@code onToolExecuted} callbacks — the only place a {@code TOOL_CALL}/{@code DELEGATION} trace
 * row was ever written — are registered on the TOP-LEVEL turn's own {@code TokenStream} only.
 * {@code DelegatingSubagentTool.runToCompletion} drains a delegated child's OWN {@code TokenStream}
 * (a completely separate LangChain4j call, one level down) with no such callbacks at all, so a
 * child's own tool calls (e.g. a subagent calling its own granted HTTP tool) never produced any
 * trace row — confirmed live: a real 5-subagent conversation showed "Tool calls (0)" in the
 * frontend's Debug tab despite 5 real HTTP calls having executed. This port lets
 * {@code DelegatingSubagentTool} record those calls itself, recursively at any delegation depth
 * (a grandchild's own {@code DelegatingSubagentTool} instance uses the same port the same way).
 */
public interface TraceRecorderPort {

    /** Mirrors the subset of {@code AgentExecutionTraceEntity.SpanType} this port ever writes —
     * kept as this module's own small enum rather than depending on the persistence-layer type. */
    enum SpanKind {
        TOOL_CALL,
        DELEGATION,
        /** A reply-check run ({@code runtime.guardrails}, docs/reply-guardrails.md). */
        GUARDRAIL
    }

    /**
     * Persists one span. {@code input}/{@code output} are pre-shaped by the caller to the exact
     * {@code {"name": ..., "arguments": ...}} / {@code {"result": ...}} convention
     * {@code ConversationService}'s trace parsers already expect (see
     * {@code ChatExecutionService.streamTurn}'s own {@code onToolExecuted} for the shape this
     * mirrors) — this port stays agnostic of that convention, it just writes what it's given.
     */
    void recordSpan(
            UUID conversationId,
            UUID agentId,
            UUID parentTraceId,
            SpanKind kind,
            JsonNode input,
            JsonNode output,
            Integer latencyMs,
            String error,
            Instant startedAt);
}
