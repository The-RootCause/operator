package com.platform.persistence.jpa.entity;

/** The kind of execution span an {@code AgentExecutionTraceEntity} row records. */
public enum SpanType {
    LLM_CALL,
    TOOL_CALL,
    RETRIEVAL,
    DELEGATION,
    /** A conversation's creation — see {@code ChatExecutionService.startConversation}. One per
     * conversation, always the root ({@code parent_trace_id = null}). */
    CONVERSATION_INIT,
    /** A real {@code conversation_state} write — either a declared-default seed at conversation
     * creation ({@code parentTraceId = } the conversation's {@code CONVERSATION_INIT} row) or a
     * mid-conversation {@code state.set(...)} from a {@code JAVASCRIPT} tool. Carries a genuine
     * {@code beforeValue}/{@code afterValue} pair in its {@code output} column, unlike the
     * synthesized-at-read-time event this replaced (see {@code TimelineEvent}'s javadoc history). */
    STATE_UPDATE,
    /** A {@code transfer_to_<slug>} hop: input {@code {fromAgentId, toAgentId, reason}} (docs/agent-routing.md). */
    AGENT_TRANSFER,
    /** A {@code return_to_caller} hop, or a one-shot direct-tool agent popping itself off the stack. */
    AGENT_RETURN,
    /** A reply-check run ({@code runtime.guardrails}, docs/reply-guardrails.md): output = the outcome
     * ({@code outcome, checks, violations, finalViolations, attempts, language, grounding, tokens, ...});
     * parent = the invocation's {@code LLM_CALL} row. */
    GUARDRAIL
}
