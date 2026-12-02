package com.platform.application.conversation;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * One event in a conversation's chronological debug timeline (see
 * {@link ConversationService#getTimeline(UUID)}). Every variant carries a real
 * {@code timestamp} (sourced from {@code conversation_messages.created_at} or
 * {@code agent_execution_traces.started_at}/{@code +latency_ms}) so the frontend can sort/animate
 * them without guessing at ordering.
 *
 * <p>Serialized with a literal {@code type} discriminator field (no {@code @JsonTypeInfo} needed —
 * Jackson serializes {@code List<TimelineEvent>} by each element's runtime record type, and each
 * record already carries its own {@code type} string), matching the flat event-kind vocabulary the
 * frontend x-ray/transcript/debug views are built against: {@code message}, {@code tool_call},
 * {@code kb_retrieval}, {@code state_update}, {@code agent_invocation_start},
 * {@code agent_invocation_end}, {@code conversation_init}.
 *
 * <p><b>{@code state_update} now carries a real {@code beforeValue}</b> (previously always
 * {@code null} — see git history for the old javadoc explaining why): {@code state_update} events
 * are now sourced from real, append-only {@code agent_execution_traces} rows
 * ({@code span_type = STATE_UPDATE}, written by {@code ConversationStarter.seedInitialState}
 * at conversation creation and {@code ToolVariablesPortImpl.saveConversationState} for every
 * mid-conversation {@code state.set(...)}), each carrying a genuine before/after pair captured at
 * write time — not synthesized from {@code conversation_state}'s current-value-only rows at read
 * time. {@link ConversationService#getTimeline} falls back to the old synthesis
 * ({@code beforeValue = null}, sourced from {@code conversation_state} directly) only for a
 * conversation that predates this change and so has no real {@code STATE_UPDATE} trace rows at all.
 */
public sealed interface TimelineEvent {

    String type();

    Instant timestamp();

    /**
     * One persisted {@code conversation_messages} row (role {@code user} or {@code assistant}).
     * {@code metadata} is the row's {@code metadata} jsonb minus internal keys
     * ({@code modelInput}) — e.g. {@code {"attachments": [{url, filename, mimeType, size, s3Key}]}}
     * for a V4 file turn, or the V4 action ({@code {"v4Action": {...}}}); {@code null} when none.
     */
    record MessageEvent(
            String type,
            Instant timestamp,
            UUID messageId,
            String role,
            String content,
            JsonNode metadata,
            /** The agent that wrote an assistant message ({@code metadata.agent}); null for user/older rows. */
            UUID agentId,
            String agentSlug,
            String agentName
    ) implements TimelineEvent {
    }

    /**
     * One non-delegation tool call ({@code agent_execution_traces.span_type = TOOL_CALL}).
     * {@code arguments}/{@code result} are best-effort re-parsed JSON (the persisted trace stores
     * them as raw JSON-text strings inside the {@code input}/{@code output} jsonb columns; a value
     * that isn't valid JSON is left as a plain string node).
     */
    record ToolCallEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            UUID parentTraceId,
            String toolName,
            JsonNode arguments,
            JsonNode result,
            Integer latencyMs,
            String error,
            /** The agent that made the call (a delegated child's own calls carry the child). */
            UUID agentId,
            String agentSlug,
            String agentName
    ) implements TimelineEvent {
    }

    /**
     * One RAG retrieval ({@code span_type = RETRIEVAL}). {@code sources} is the raw
     * {@code [{text, metadata}, ...]} array captured off {@code TokenStream#onRetrieved} — per-source
     * knowledge-base attribution isn't available (the retriever fuses results across every linked
     * KB before this callback fires; see {@code TurnPersistence#recordRetrieval}), so this
     * can't say *which* knowledge base a given source came from, only that a retrieval happened.
     */
    record KbRetrievalEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            UUID parentTraceId,
            JsonNode sources,
            int sourceCount,
            // True when the best normalised relevance was below 0.5 (docs/retrieval.md); null on older rows.
            Boolean weakHit,
            /** The agent whose turn retrieved. */
            UUID agentId,
            String agentSlug,
            String agentName
    ) implements TimelineEvent {
    }

    /**
     * Agent routing ({@code AGENT_TRANSFER} / {@code AGENT_RETURN} trace rows, docs/agent-routing.md):
     * {@code type} is {@code agent_transfer} or {@code agent_return}. {@code capped} = the hop cap stopped
     * a transfer; {@code oneShot} = a direct-tool agent popped itself; {@code reset} = the
     * {@code POST .../active-agent/reset} endpoint.
     */
    record AgentRoutingEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            UUID parentTraceId,
            UUID fromAgentId,
            String fromAgentSlug,
            String fromAgentName,
            UUID toAgentId,
            String toAgentSlug,
            String toAgentName,
            String reason,
            boolean capped,
            boolean oneShot,
            boolean reset
    ) implements TimelineEvent {
    }

    /**
     * One reply-check run ({@code GUARDRAIL} trace row, {@code runtime.guardrails},
     * docs/reply-guardrails.md): {@code outcome} is {@code passed|corrected|kept_draft|observed|error};
     * {@code violations} were found on the draft, {@code finalViolations} are left on the delivered reply
     * (each {@code {rule, message}}); {@code attempts} = corrective re-prompts made; tokens are the
     * reply-check calls' (also counted on the invocation's own row).
     */
    record ReplyCheckEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            UUID parentTraceId,
            String outcome,
            JsonNode checks,
            JsonNode violations,
            JsonNode finalViolations,
            int attempts,
            Integer latencyMs,
            Integer tokensIn,
            Integer tokensOut,
            UUID agentId,
            String agentSlug,
            String agentName
    ) implements TimelineEvent {
    }

    /**
     * {@code hop_cap_reached}: the hop cap ({@code platform.chat.max-agent-hops}) stopped a pending
     * transfer/return (docs/agent-routing.md). Derived from the capped routing row's
     * {@code hopCapReached} payload; {@code agent*} is the last hop's agent, {@code fallback} = no hop
     * produced text and the reply was the configured fallback message.
     */
    record HopCapReachedEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            UUID agentId,
            String agentSlug,
            String agentName,
            int hops,
            int maxHops,
            boolean fallback
    ) implements TimelineEvent {
    }

    /**
     * One {@code conversation_state} key write — see interface javadoc for the real-vs-synthesized
     * distinction. {@code traceId}/{@code parentTraceId} are {@code null} for a synthesized (legacy,
     * pre-real-tracing conversation) event, real for one sourced from an actual {@code STATE_UPDATE}
     * trace row — {@code parentTraceId} is the conversation's {@code CONVERSATION_INIT} row for a
     * declared-default seed, or a best-effort "whatever trace was open" heuristic for a mid-turn
     * {@code state.set(...)} (see {@code ToolVariablesPortImpl.saveConversationState}'s javadoc).
     */
    record StateUpdateEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            UUID parentTraceId,
            String variableName,
            JsonNode beforeValue,
            JsonNode afterValue,
            /** Who wrote it, when recorded: {@code runtime:<keyPrefix>} (runtime transcript state API /
             * Voiceflow interact), a user id ({@code PATCH .../state}); {@code null} for a tool's own
             * {@code state.set} or a seeded value (see the CONVERSATION_INIT-time {@code source}). */
            String actor
    ) implements TimelineEvent {
    }

    /**
     * A conversation's creation ({@code span_type = CONVERSATION_INIT}) — always the timeline's
     * first event, always a root ({@code parentTraceId} is always {@code null} by construction, see
     * {@code SpanType.CONVERSATION_INIT}'s javadoc for why no OTel span represents this).
     * {@code metadata} is whatever was actually resolvable at conversation-creation time —
     * {@code principalId}/{@code environmentId}/{@code branch} — see
     * {@code ConversationStarter.recordConversationInit}.
     */
    record ConversationInitEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            JsonNode metadata
    ) implements TimelineEvent {
    }

    /**
     * The start of one agent/subagent invocation. {@code isRoot=true} for the conversation's own
     * agent's turn ({@code span_type = LLM_CALL}); {@code isRoot=false} for a delegated subagent
     * invocation ({@code span_type = DELEGATION}, one per {@code delegate_to_<slug>} tool call).
     */
    record AgentInvocationStartEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            UUID parentTraceId,
            UUID agentId,
            String agentSlug,
            String agentName,
            boolean isRoot,
            JsonNode input
    ) implements TimelineEvent {
    }

    /** The matching end marker for {@link AgentInvocationStartEvent} (same {@code traceId}). */
    record AgentInvocationEndEvent(
            String type,
            Instant timestamp,
            UUID traceId,
            UUID parentTraceId,
            UUID agentId,
            String agentSlug,
            String agentName,
            boolean isRoot,
            Integer latencyMs,
            JsonNode output,
            String error
    ) implements TimelineEvent {
    }

    /**
     * A human-handoff marker ({@code conversation_handoff_events}): {@code kind} is
     * {@code requested | started | ended | failed | relay_failed | relayed}; {@code detail} carries the
     * agent ({@code {id, name, avatarUrl}}) for {@code started}, the error for failures, etc.
     */
    record HandoffEvent(
            String type,
            Instant timestamp,
            UUID handoffId,
            String kind,
            JsonNode detail
    ) implements TimelineEvent {
    }
}
