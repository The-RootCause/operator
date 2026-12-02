package com.platform.application.chat.routing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The pure state machine behind a turn's agent hops (docs/agent-routing.md). No I/O:
 * {@code HopLoopRunner} runs a hop, then asks {@link #afterHop} what happens next and applies the
 * returned stack / event / next hop.
 *
 * <p>The <b>stack</b> holds the transferred-to agents, bottom first; empty means the conversation's root
 * agent is active. The active agent is the top entry (or the root); its <em>caller</em> is the entry below
 * it (or the root).
 *
 * <p>Rules, in priority order:
 * <ol>
 *   <li><b>One-shot direct-tool agent.</b> A {@code runtime.directTool} agent that is the active,
 *       transferred-to agent pops itself after its hop: its message is the turn's reply and later turns
 *       route back to its caller. It never stays sticky.</li>
 *   <li><b>Transfer</b> ({@code transfer_to_<slug>}): the target is pushed and answers the same user
 *       message in a new hop. Transferring to an agent already on the chain (root or stack) unwinds the
 *       stack to it instead of pushing a duplicate.</li>
 *   <li><b>Return</b> ({@code return_to_caller}): the active agent is popped and its caller resumes in a
 *       new hop.</li>
 *   <li>Otherwise the turn ends.</li>
 * </ol>
 * <b>Hop cap:</b> at most {@code maxHops} hops run per turn. A transfer requested by the last allowed hop
 * is recorded ({@code capped}) but not applied; a return is applied (the caller answers next turn) but
 * no further hop runs.
 */
public final class AgentRouter {

    public static final int DEFAULT_MAX_HOPS = 4;

    private final int maxHops;

    public AgentRouter(int maxHops) {
        this.maxHops = Math.max(1, maxHops);
    }

    public int maxHops() {
        return maxHops;
    }

    /** One stack entry: an agent made active by a transfer. */
    public record StackEntry(UUID agentId, String reason, UUID fromAgentId, Instant at) {
    }

    /** What the hop's agent asked for (from {@code transfer_to_*} / {@code return_to_caller}); {@code null} = nothing. */
    public sealed interface Decision {
    }

    public record TransferTo(UUID targetAgentId, String reason) implements Decision {
    }

    public record ReturnToCaller(String reason) implements Decision {
    }

    /** A routing change to record (trace row + SSE event). */
    public record RoutingEvent(Kind kind, UUID fromAgentId, UUID toAgentId, String reason, boolean capped, boolean oneShot) {
        public enum Kind { TRANSFER, RETURN }
    }

    /**
     * @param stack       the stack after this hop (possibly unchanged)
     * @param event       the routing change to record, or {@code null}
     * @param nextAgentId the agent of the next hop in this turn, or {@code null} to end the turn
     */
    public record HopOutcome(List<StackEntry> stack, RoutingEvent event, UUID nextAgentId) {

        public boolean endsTurn() {
            return nextAgentId == null;
        }
    }

    public static UUID activeAgent(List<StackEntry> stack, UUID rootAgentId) {
        return stack == null || stack.isEmpty() ? rootAgentId : stack.get(stack.size() - 1).agentId();
    }

    /** The agent {@code return_to_caller} returns to, {@code null} when the root is active. */
    public static UUID callerOf(List<StackEntry> stack, UUID rootAgentId) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        return stack.size() == 1 ? rootAgentId : stack.get(stack.size() - 2).agentId();
    }

    /** Root first, active agent last. */
    public static List<UUID> chain(List<StackEntry> stack, UUID rootAgentId) {
        List<UUID> chain = new ArrayList<>();
        chain.add(rootAgentId);
        if (stack != null) {
            stack.forEach(entry -> chain.add(entry.agentId()));
        }
        return chain;
    }

    /**
     * @param hopAgentId         the agent that just ran
     * @param hopAgentDirectTool whether it is a {@code runtime.directTool} agent
     * @param decision           its routing decision, or {@code null}
     * @param hopsDone           hops run so far this turn, including this one (1-based)
     */
    public HopOutcome afterHop(List<StackEntry> stack, UUID rootAgentId, UUID hopAgentId, boolean hopAgentDirectTool,
                               Decision decision, int hopsDone, Instant now) {
        List<StackEntry> current = stack == null ? List.of() : List.copyOf(stack);
        boolean capReached = hopsDone >= maxHops;

        if (hopAgentDirectTool && !current.isEmpty() && current.get(current.size() - 1).agentId().equals(hopAgentId)) {
            List<StackEntry> popped = current.subList(0, current.size() - 1);
            return new HopOutcome(List.copyOf(popped), new RoutingEvent(RoutingEvent.Kind.RETURN, hopAgentId,
                    activeAgent(popped, rootAgentId), null, false, true), null);
        }
        if (decision instanceof TransferTo transfer) {
            if (capReached) {
                return new HopOutcome(current, new RoutingEvent(RoutingEvent.Kind.TRANSFER, hopAgentId,
                        transfer.targetAgentId(), transfer.reason(), true, false), null);
            }
            List<UUID> chain = chain(current, rootAgentId);
            int existing = chain.indexOf(transfer.targetAgentId());
            List<StackEntry> next;
            if (existing >= 0) {
                // Already on the chain: unwind to it (index 0 = root → empty stack).
                next = List.copyOf(current.subList(0, existing));
            } else {
                next = new ArrayList<>(current);
                next.add(new StackEntry(transfer.targetAgentId(), transfer.reason(), hopAgentId, now));
                next = List.copyOf(next);
            }
            return new HopOutcome(next, new RoutingEvent(RoutingEvent.Kind.TRANSFER, hopAgentId,
                    transfer.targetAgentId(), transfer.reason(), false, false), transfer.targetAgentId());
        }
        if (decision instanceof ReturnToCaller ret && !current.isEmpty()) {
            List<StackEntry> popped = List.copyOf(current.subList(0, current.size() - 1));
            UUID caller = activeAgent(popped, rootAgentId);
            return new HopOutcome(popped, new RoutingEvent(RoutingEvent.Kind.RETURN, hopAgentId, caller,
                    ret.reason(), capReached, false), capReached ? null : caller);
        }
        return new HopOutcome(current, null, null);
    }
}
