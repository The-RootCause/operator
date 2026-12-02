package com.platform.langchain4j;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.langchain4j.prompt.PromptLayer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Carries subagent-delegation bookkeeping through a chat turn: how many levels of delegation deep
 * the current call is, and which agent ids have already been visited on this delegation chain. Also
 * carries {@code callerInputs} — the raw, per-turn text the invoking context supplied (the
 * top-level user message, or a delegated turn's own task text) — so a tool call's {@code
 * source: "caller"} param binding (see {@code platform-langchain4j/CLAUDE.md}'s "Variable system"
 * section) has something to read. Immutable — {@link #withChild(UUID)}/{@link #withChild(UUID, Map)}
 * return a new instance rather than mutating this one, so a parent's context is unaffected by a
 * child's (or sibling's) delegation.
 *
 * <p><b>{@code rootTraceId}</b> — the conversation's current top-level turn's own
 * {@code agent_execution_traces} row id (an {@code AgentExecutionTraceEntity.SpanType.LLM_CALL}
 * row, set by {@code ChatExecutionService.streamTurn} on the root context before assembly).
 * Threaded unchanged through every {@link #withChild} call, at any delegation depth — a deliberate
 * simplification: rather than building a real per-delegation-boundary trace tree app-side (which
 * would need a cross-callback correlation mechanism symmetric to
 * {@code AgentInvocationSpanRegistry}'s OTel-side one, since a delegated child's own
 * {@code beforeToolExecution}/{@code execute()} calls aren't guaranteed to run on the same thread —
 * see that class's javadoc for the exact thread-hop this module already worked around once), every
 * trace row this turn ever produces (root-level or however deeply delegated) is parented directly
 * under the same top-level {@code LLM_CALL} row. This is enough for {@code ConversationService
 * .getTimeline} to place a delegated child's own tool calls at their correct chronological position
 * (sorted by real timestamp, not by trace-tree walk) — see {@code DelegatingSubagentTool
 * .runToCompletion} for where this is actually used to close the "a delegated subagent's own tool
 * calls never appear in the parent conversation's timeline at all" gap. {@code null} for an
 * assembly that has no conversation (e.g. a standalone test-run) or predates this field.
 */
public final class ExecutionContext {

    /** Default cap on delegation depth when none is explicitly configured. */
    public static final int DEFAULT_MAX_DELEGATION_DEPTH = 5;

    private final int delegationDepth;
    private final Set<UUID> visitedAgentIds;
    private final int maxDelegationDepth;
    private final Map<String, JsonNode> callerInputs;
    private final UUID rootTraceId;
    // Prompt layers of the agents above the one this context is handed to (root first): the
    // delegation/transfer chain SystemPromptComposer inherits shared instructions/guardrails from.
    private final List<PromptLayer> ancestorLayers;

    public ExecutionContext(int maxDelegationDepth) {
        this(0, Set.of(), maxDelegationDepth, Map.of(), null, List.of());
    }

    /**
     * Root-level context (depth 0, default max depth) seeded with this top-level turn's caller
     * inputs — used by {@code ChatExecutionService.streamTurn} to seed {@code {"message": <the
     * userMessage text>}}. No {@code rootTraceId} — use {@link #withRootTraceId} once the turn's
     * {@code LLM_CALL} trace row has actually been persisted (id not known yet at this constructor).
     */
    public ExecutionContext(Map<String, JsonNode> callerInputs) {
        this(0, Set.of(), DEFAULT_MAX_DELEGATION_DEPTH, callerInputs, null, List.of());
    }

    private ExecutionContext(
            int delegationDepth, Set<UUID> visitedAgentIds, int maxDelegationDepth, Map<String, JsonNode> callerInputs,
            UUID rootTraceId, List<PromptLayer> ancestorLayers) {
        this.ancestorLayers = ancestorLayers == null ? List.of() : List.copyOf(ancestorLayers);
        this.delegationDepth = delegationDepth;
        this.visitedAgentIds = Collections.unmodifiableSet(new HashSet<>(visitedAgentIds));
        this.maxDelegationDepth = maxDelegationDepth;
        this.callerInputs = callerInputs == null ? Map.of() : Map.copyOf(callerInputs);
        this.rootTraceId = rootTraceId;
    }

    public int delegationDepth() {
        return delegationDepth;
    }

    public Set<UUID> visitedAgentIds() {
        return visitedAgentIds;
    }

    public int maxDelegationDepth() {
        return maxDelegationDepth;
    }

    /**
     * The raw per-turn text bucket supplied by whatever invoked this call — {@code {"message": ...}}
     * for a top-level turn, {@code {"task": ...}} for a delegated turn (see
     * {@code platform-langchain4j/CLAUDE.md}'s "Variable system" section for the exact scoping).
     * Never {@code null}; empty when no caller input was seeded (e.g. the no-arg/legacy
     * constructors).
     */
    public Map<String, JsonNode> callerInputs() {
        return callerInputs;
    }

    /**
     * {@code callerInputs} key under which {@code DelegatingSubagentTool} hands the customer's raw message
     * to a delegated child (next to the child's own {@code task}), so the child's reply checks
     * ({@code runtime.guardrails.languageMatch}) and {@code source: "CALLER"} bindings see the original
     * language, not only the parent's task text.
     */
    public static final String CUSTOMER_MESSAGE_KEY = "customerMessage";

    /**
     * The customer's raw message for this turn — never the retrieval-augmented text the model saw:
     * {@code callerInputs.customerMessage} (a delegated child), else {@code callerInputs.message} (a
     * top-level hop, including a transfer target), else {@code null}.
     */
    public String customerMessage() {
        JsonNode explicit = callerInputs.get(CUSTOMER_MESSAGE_KEY);
        if (explicit != null && explicit.isTextual()) {
            return explicit.asText();
        }
        JsonNode message = callerInputs.get("message");
        return message != null && message.isTextual() ? message.asText() : null;
    }

    /** See class javadoc. {@code null} if never set. */
    public UUID rootTraceId() {
        return rootTraceId;
    }

    /**
     * Returns a copy of this context carrying {@code rootTraceId} — called once, by
     * {@code ChatExecutionService.streamTurn}, right after the turn's {@code LLM_CALL} trace row is
     * persisted and its real id is known. Every {@link #withChild} call from that point on threads
     * the same id forward unchanged (see class javadoc).
     */
    public ExecutionContext withRootTraceId(UUID rootTraceId) {
        return new ExecutionContext(delegationDepth, visitedAgentIds, maxDelegationDepth, callerInputs, rootTraceId,
                ancestorLayers);
    }

    /** Prompt layers of the agents above the one this context belongs to, root first. Never {@code null}. */
    public List<PromptLayer> ancestorLayers() {
        return ancestorLayers;
    }

    /** A copy with {@code layer} appended to {@link #ancestorLayers()} (the parent handing this context to a child). */
    public ExecutionContext withAncestorLayer(PromptLayer layer) {
        List<PromptLayer> next = new ArrayList<>(ancestorLayers);
        next.add(layer);
        return new ExecutionContext(delegationDepth, visitedAgentIds, maxDelegationDepth, callerInputs, rootTraceId, next);
    }

    /** A copy with {@link #ancestorLayers()} replaced (a transfer hop seeds the stack's chain). */
    public ExecutionContext withAncestorLayers(List<PromptLayer> layers) {
        return new ExecutionContext(delegationDepth, visitedAgentIds, maxDelegationDepth, callerInputs, rootTraceId, layers);
    }

    /**
     * Returns a new context one level deeper, with {@code childAgentId} added to the visited set,
     * carrying no caller inputs forward. Delegates to {@link #withChild(UUID, Map)} with an empty
     * map — prefer that overload when the caller actually has a per-delegation input bucket to
     * thread through (e.g. {@code DelegatingSubagentTool}'s own task text).
     *
     * @throws IllegalStateException if the resulting depth would exceed {@link #maxDelegationDepth()}
     *                                or if {@code childAgentId} is already in {@link #visitedAgentIds()}
     *                                (a delegation cycle)
     */
    public ExecutionContext withChild(UUID childAgentId) {
        return withChild(childAgentId, Map.of());
    }

    /**
     * Returns a new context one level deeper, with {@code childAgentId} added to the visited set and
     * {@code callerInputs} set to the given bucket (the child's own caller-supplied inputs — e.g.
     * {@code {"task": <the task text handed to this child>}} — not the parent's). Carries
     * {@link #rootTraceId()} forward unchanged — see class javadoc.
     *
     * @throws IllegalStateException if the resulting depth would exceed {@link #maxDelegationDepth()}
     *                                or if {@code childAgentId} is already in {@link #visitedAgentIds()}
     *                                (a delegation cycle)
     */
    public ExecutionContext withChild(UUID childAgentId, Map<String, JsonNode> callerInputs) {
        if (delegationDepth + 1 > maxDelegationDepth) {
            throw new IllegalStateException(
                    "Delegation depth would exceed max of " + maxDelegationDepth + " (attempted to delegate to "
                            + childAgentId + " at depth " + (delegationDepth + 1) + ")");
        }
        if (visitedAgentIds.contains(childAgentId)) {
            throw new IllegalStateException(
                    "Delegation cycle detected: agent " + childAgentId + " is already in this delegation chain");
        }
        Set<UUID> nextVisited = new HashSet<>(visitedAgentIds);
        nextVisited.add(childAgentId);
        return new ExecutionContext(delegationDepth + 1, nextVisited, maxDelegationDepth, callerInputs, rootTraceId,
                ancestorLayers);
    }
}
