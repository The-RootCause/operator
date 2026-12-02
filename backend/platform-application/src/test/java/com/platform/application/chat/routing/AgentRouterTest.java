package com.platform.application.chat.routing;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentRouterTest {

    private static final UUID ROOT = UUID.randomUUID();
    private static final UUID BILLING = UUID.randomUUID();
    private static final UUID REFUNDS = UUID.randomUUID();
    private static final UUID HANDOFF = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private final AgentRouter router = new AgentRouter(3);

    @Test
    void noDecisionEndsTheTurnAndKeepsTheStack() {
        AgentRouter.HopOutcome outcome = router.afterHop(List.of(), ROOT, ROOT, false, null, 1, NOW);
        assertTrue(outcome.endsTurn());
        assertNull(outcome.event());
        assertEquals(List.of(), outcome.stack());
    }

    @Test
    void transferPushesTheTargetAndRunsItInTheSameTurn() {
        AgentRouter.HopOutcome outcome = router.afterHop(List.of(), ROOT, ROOT, false,
                new AgentRouter.TransferTo(BILLING, "invoice question"), 1, NOW);
        assertEquals(BILLING, outcome.nextAgentId());
        assertEquals(1, outcome.stack().size());
        assertEquals(new AgentRouter.StackEntry(BILLING, "invoice question", ROOT, NOW), outcome.stack().get(0));
        assertEquals(AgentRouter.RoutingEvent.Kind.TRANSFER, outcome.event().kind());
        assertEquals(BILLING, AgentRouter.activeAgent(outcome.stack(), ROOT));
        assertEquals(ROOT, AgentRouter.callerOf(outcome.stack(), ROOT));
    }

    @Test
    void nestedTransferAndReturnWalkTheStack() {
        List<AgentRouter.StackEntry> one = router.afterHop(List.of(), ROOT, ROOT, false,
                new AgentRouter.TransferTo(BILLING, null), 1, NOW).stack();
        AgentRouter.HopOutcome two = router.afterHop(one, ROOT, BILLING, false,
                new AgentRouter.TransferTo(REFUNDS, "refund"), 2, NOW);
        assertEquals(List.of(ROOT, BILLING, REFUNDS), AgentRouter.chain(two.stack(), ROOT));
        assertEquals(BILLING, AgentRouter.callerOf(two.stack(), ROOT));

        // Next turn: refunds returns, billing resumes in the same turn.
        AgentRouter.HopOutcome back = router.afterHop(two.stack(), ROOT, REFUNDS, false,
                new AgentRouter.ReturnToCaller("refund issued"), 1, NOW);
        assertEquals(BILLING, back.nextAgentId());
        assertEquals(List.of(ROOT, BILLING), AgentRouter.chain(back.stack(), ROOT));
        assertEquals(AgentRouter.RoutingEvent.Kind.RETURN, back.event().kind());
        assertEquals(REFUNDS, back.event().fromAgentId());
        assertEquals(BILLING, back.event().toAgentId());
        assertEquals("refund issued", back.event().reason());
    }

    @Test
    void transferToAnAgentAlreadyOnTheChainUnwindsInsteadOfPushingADuplicate() {
        List<AgentRouter.StackEntry> stack = List.of(
                new AgentRouter.StackEntry(BILLING, null, ROOT, NOW),
                new AgentRouter.StackEntry(REFUNDS, null, BILLING, NOW));
        AgentRouter.HopOutcome toRoot = router.afterHop(stack, ROOT, REFUNDS, false,
                new AgentRouter.TransferTo(ROOT, "general"), 1, NOW);
        assertEquals(List.of(), toRoot.stack());
        assertEquals(ROOT, toRoot.nextAgentId());
        AgentRouter.HopOutcome toBilling = router.afterHop(stack, ROOT, REFUNDS, false,
                new AgentRouter.TransferTo(BILLING, null), 1, NOW);
        assertEquals(List.of(ROOT, BILLING), AgentRouter.chain(toBilling.stack(), ROOT));
    }

    @Test
    void hopCapStopsATransferWithoutApplyingIt() {
        List<AgentRouter.StackEntry> stack = List.of(new AgentRouter.StackEntry(BILLING, null, ROOT, NOW));
        AgentRouter.HopOutcome outcome = router.afterHop(stack, ROOT, BILLING, false,
                new AgentRouter.TransferTo(REFUNDS, "x"), 3, NOW);
        assertTrue(outcome.endsTurn());
        assertTrue(outcome.event().capped());
        assertEquals(stack, outcome.stack());
    }

    @Test
    void hopCapAppliesAReturnButRunsNoFurtherHop() {
        List<AgentRouter.StackEntry> stack = List.of(new AgentRouter.StackEntry(BILLING, null, ROOT, NOW));
        AgentRouter.HopOutcome outcome = router.afterHop(stack, ROOT, BILLING, false,
                new AgentRouter.ReturnToCaller("done"), 3, NOW);
        assertTrue(outcome.endsTurn());
        assertTrue(outcome.event().capped());
        assertEquals(List.of(), outcome.stack());
    }

    @Test
    void aSimulatedPingPongTurnRunsExactlyMaxHops() {
        List<AgentRouter.StackEntry> stack = List.of();
        UUID agent = ROOT;
        int hops = 0;
        while (true) {
            hops++;
            AgentRouter.Decision decision = agent.equals(ROOT)
                    ? new AgentRouter.TransferTo(BILLING, null) : new AgentRouter.ReturnToCaller(null);
            AgentRouter.HopOutcome outcome = router.afterHop(stack, ROOT, agent, false, decision, hops, NOW);
            stack = outcome.stack();
            if (outcome.endsTurn()) {
                break;
            }
            agent = outcome.nextAgentId();
        }
        assertEquals(router.maxHops(), hops);
    }

    @Test
    void directToolAgentIsOneShotAndPopsItselfAfterItsHop() {
        List<AgentRouter.StackEntry> stack = List.of(new AgentRouter.StackEntry(HANDOFF, "human please", ROOT, NOW));
        AgentRouter.HopOutcome outcome = router.afterHop(stack, ROOT, HANDOFF, true, null, 2, NOW);
        assertTrue(outcome.endsTurn(), "its message is the reply; no caller hop in this turn");
        assertEquals(List.of(), outcome.stack(), "later turns route back to the caller");
        assertTrue(outcome.event().oneShot());
        assertEquals(ROOT, outcome.event().toAgentId());
    }

    @Test
    void directToolRootAgentHasNothingToPop() {
        AgentRouter.HopOutcome outcome = router.afterHop(List.of(), ROOT, ROOT, true, null, 1, NOW);
        assertTrue(outcome.endsTurn());
        assertNull(outcome.event());
    }

    @Test
    void returnWithoutACallerIsIgnored() {
        AgentRouter.HopOutcome outcome = router.afterHop(List.of(), ROOT, ROOT, false,
                new AgentRouter.ReturnToCaller(null), 1, NOW);
        assertTrue(outcome.endsTurn());
        assertNull(outcome.event());
        assertFalse(outcome.stack().iterator().hasNext());
    }
}
