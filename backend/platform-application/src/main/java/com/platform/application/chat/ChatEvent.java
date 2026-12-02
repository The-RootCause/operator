package com.platform.application.chat;

import java.util.Map;

/**
 * A single event of one streamed chat turn, translated by {@code platform-api}'s SSE controller
 * into the named SSE events the frontend codes against: {@code token}, {@code tool_call.start},
 * {@code tool_call.end}, {@code delegation.start}, {@code message.done}.
 *
 * <p><b>Note</b>: LangChain4j's real {@code TokenStream} (see {@code platform-langchain4j}'s
 * {@code Assistant}) on the 1.20.0 line exposes a genuine pre-execution hook —
 * {@code beforeToolExecution(Consumer<BeforeToolExecution>)} — so {@link TurnStreamObserver}
 * emits {@link ToolCallStartEvent} (and {@link DelegationStartEvent}) at actual call start, and
 * {@link ToolCallEndEvent} at actual completion from {@code onToolExecuted}, correlated by a
 * locally-generated id (see {@code TurnStreamObserver.PendingToolCall}). Earlier versions of
 * this module targeted the 1.0.0-beta4 line, which only exposed the post-completion callback —
 * that limitation no longer applies.
 */
public sealed interface ChatEvent {

    record TokenEvent(String token) implements ChatEvent {
    }

    record ToolCallStartEvent(String id, String toolName, String argumentsJson) implements ChatEvent {
    }

    /**
     * {@code latencyMs} is the tool's real server-side execution time (LangChain4j's
     * {@code ToolExecution.duration()}, else start-to-end on the server clock) — the same value the
     * persisted TOOL_CALL trace span records. The client must not derive latency from SSE receive
     * times: start/end events are frequently flushed together, which showed {@code 0ms}/{@code 1ms}
     * for 119-399 ms calls.
     */
    record ToolCallEndEvent(String id, String result, long latencyMs) implements ChatEvent {
    }

    record DelegationStartEvent(String childAgentSlug) implements ChatEvent {
    }

    record DoneEvent(String fullResponse) implements ChatEvent {
    }

    /**
     * A failed turn. {@code agent} ({@code {id, slug, name}}) and {@code hop} name the hop that failed
     * (docs/agent-routing.md) — not always the root agent; both null when the failure happened before
     * any hop started (e.g. an ended conversation).
     */
    record ErrorEvent(String message, Map<String, Object> agent, Integer hop) implements ChatEvent {

        public ErrorEvent(String message) {
            this(message, null, null);
        }
    }

    /**
     * Human handoff ({@code com.platform.application.handoff.HumanHandoffService}): {@code phase}
     * {@code relayed} (the turn's user message went to the human agent; the AI did not run — the turn
     * then completes with an empty {@link DoneEvent}) or {@code requested} (the
     * {@code request_human_handoff} tool fired). {@code data.traces} carries V4 traces when present.
     */
    record HandoffEvent(String phase, Map<String, Object> data) implements ChatEvent {
    }

    /**
     * Agent routing (docs/agent-routing.md). {@code phase}:
     * <ul>
     *   <li>{@code active} — a hop starts: {@code data = {agent: {id, slug, name}, hop}} (SSE {@code agent});
     *       every token until the next {@code active} belongs to that agent.</li>
     *   <li>{@code transfer} — {@code {from, to, reason, capped}} (SSE {@code agent_transfer}).</li>
     *   <li>{@code return} — {@code {from, to, reason, oneShot, capped}} (SSE {@code agent_return}).</li>
     *   <li>{@code hop_cap_reached} — {@code {hops, maxHops, agent, fallback}} (SSE {@code hop_cap_reached}):
     *       the hop cap stopped a transfer/return; {@code fallback} = no hop produced text, so the reply is
     *       the configured fallback message.</li>
     * </ul>
     */
    record AgentEvent(String phase, Map<String, Object> data) implements ChatEvent {
    }
}
