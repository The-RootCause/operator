// Pure, framework-free derivations over one conversation's `TimelineEvent[]` for the 2026-11
// redesign's detail tabs (Transcript, Trace, X-Ray header): turn grouping, a span
// tree with real start/end times, state-after-turn snapshots, a per-turn "where time went"
// breakdown, and the header's status pill. Everything here is computed from timestamps/latencies the
// backend genuinely returns — see `backend/platform-application/.../conversation/ConversationService
// .java`: `tool_call.timestamp` is the trace row's `started_at` (so `timestamp + latencyMs` is a real
// end), `agent_invocation_start`/`_end` are real start/end pairs, and `message`/`state_update`/
// `kb_retrieval` are single instants (rendered as points, never given a made-up duration).

import type {
  AgentInvocationEndTimelineEvent,
  AgentInvocationStartTimelineEvent,
  ConversationInitTimelineEvent,
  HandoffTimelineEvent,
  MessageTimelineEvent,
  StateUpdateTimelineEvent,
  TimelineEvent
} from '@/types/platform';
import { buildNestedActivity, type ActivityNode, type NonMessageEvent } from './timeline-nesting';
import { ts } from './format';

export type { ConversationInitTimelineEvent, HandoffTimelineEvent };

/** Every timeline event, `conversation_init` and `handoff` markers included (`TimelineEvent` lists them). */
export type RichEvent = TimelineEvent;

export interface IndexedEvent {
  event: RichEvent;
  /** Position in the conversation's full event array — stable id for selection/sync. */
  index: number;
}

export interface Turn {
  /** 0-based. */
  index: number;
  events: IndexedEvent[];
  userMessage: MessageTimelineEvent | null;
  replies: MessageTimelineEvent[];
  /** First hop's start. */
  rootStart: AgentInvocationStartTimelineEvent | null;
  /** Last hop's end. */
  rootEnd: AgentInvocationEndTimelineEvent | null;
  /** Every hop's root start, in order (more than one after a transfer/return; docs/agent-routing.md). */
  hops: AgentInvocationStartTimelineEvent[];
  startMs: number;
  endMs: number;
  /** Root invocation latency when recorded, otherwise first→last event span. */
  durationMs: number;
  error: string | null;
}

export function isRoot(e: RichEvent): e is AgentInvocationStartTimelineEvent | AgentInvocationEndTimelineEvent {
  return (e.type === 'agent_invocation_start' || e.type === 'agent_invocation_end') && e.isRoot;
}

/** End instant of an event: `timestamp + latencyMs` for a tool call, `timestamp` otherwise. */
export function eventEndMs(e: RichEvent): number {
  const start = ts(e.timestamp);
  if (e.type === 'tool_call' && e.latencyMs != null) return start + e.latencyMs;
  return start;
}

/**
 * Splits events into turns. A turn opens on a user message or a root invocation start, whichever
 * arrives first — the user message row and the root LLM_CALL trace row are persisted
 * independently, so either can carry the earlier timestamp; a new turn only begins when the
 * current one already has its own user message (or its own root start). Everything before the
 * first turn (the `conversation_init` marker, declared-state seeds) is the preamble.
 */
export function groupTurns(events: RichEvent[]): { preamble: IndexedEvent[]; turns: Turn[] } {
  const preamble: IndexedEvent[] = [];
  const raw: IndexedEvent[][] = [];
  let current: IndexedEvent[] | null = null;
  let hasUser = false;
  let hasRootStart = false;
  // Agent routing: after a transfer/return inside a turn, the next root start is that turn's next
  // hop (the receiving agent answers the same user message), not a new turn.
  let pendingHop = false;

  events.forEach((event, index) => {
    const isUser = event.type === 'message' && event.role === 'user';
    const isRootStart = event.type === 'agent_invocation_start' && event.isRoot;
    if (current && (event.type === 'agent_transfer' || event.type === 'agent_return') && !event.capped && !event.reset) {
      pendingHop = true;
    }
    if (isRootStart && current && hasRootStart && pendingHop && !isUser) {
      pendingHop = false;
      current.push({ event, index });
      return;
    }
    if (isUser || isRootStart) {
      if (isUser) pendingHop = false;
      if (!current || (isUser && hasUser) || (isRootStart && hasRootStart)) {
        current = [];
        raw.push(current);
        hasUser = false;
        hasRootStart = false;
      }
      if (isUser) hasUser = true;
      if (isRootStart) hasRootStart = true;
      current.push({ event, index });
      return;
    }
    if (!current) preamble.push({ event, index });
    else current.push({ event, index });
  });

  const turns = raw.map((items, i): Turn => {
    let userMessage: MessageTimelineEvent | null = null;
    const replies: MessageTimelineEvent[] = [];
    let rootStart: AgentInvocationStartTimelineEvent | null = null;
    let rootEnd: AgentInvocationEndTimelineEvent | null = null;
    const hops: AgentInvocationStartTimelineEvent[] = [];
    let hopLatency = 0;
    let startMs = Infinity;
    let endMs = -Infinity;
    for (const { event } of items) {
      startMs = Math.min(startMs, ts(event.timestamp));
      endMs = Math.max(endMs, eventEndMs(event));
      if (event.type === 'message') {
        if (event.role === 'user' && !userMessage) userMessage = event;
        else if (event.role !== 'user') replies.push(event);
      } else if (event.type === 'agent_invocation_start' && event.isRoot) {
        if (!rootStart) rootStart = event;
        hops.push(event);
      } else if (event.type === 'agent_invocation_end' && event.isRoot) {
        rootEnd = event;
        hopLatency += event.latencyMs ?? 0;
      }
    }
    if (!Number.isFinite(startMs)) startMs = 0;
    if (!Number.isFinite(endMs)) endMs = startMs;
    return {
      index: i,
      events: items,
      userMessage,
      replies,
      rootStart,
      rootEnd,
      hops,
      startMs,
      endMs,
      durationMs: hops.length > 1 && hopLatency > 0 ? hopLatency : (rootEnd?.latencyMs ?? Math.max(0, endMs - startMs)),
      error: rootEnd?.error ?? null
    };
  });

  return { preamble, turns };
}

/** Non-root, non-message activity of a turn, reconstructed into true delegation nesting. */
export function turnActivity(turn: Turn): ActivityNode[] {
  const nonMessage = turn.events
    .map(({ event }) => event)
    .filter(
      (e): e is NonMessageEvent =>
        e.type !== 'message' && e.type !== 'conversation_init' && e.type !== 'handoff' && !isRoot(e)
    );
  return buildNestedActivity(nonMessage);
}

/* ------------------------------------------------------------------------------------------------
 * Header status pill
 * --------------------------------------------------------------------------------------------- */

export type StatusPillTone = 'success' | 'danger' | 'primary' | 'warning' | 'neutral';

export function deriveConversationStatus(
  turns: Turn[],
  currentState: string | null | undefined
): { label: string; tone: StatusPillTone; live: boolean } {
  const state = currentState?.toUpperCase();
  if (state === 'ERRORED') return { label: 'Errored', tone: 'danger', live: false };
  if (state === 'RUNNING') return { label: 'Running', tone: 'primary', live: true };
  if (state === 'DELEGATING') return { label: 'Delegating', tone: 'warning', live: true };
  if (state === 'WAITING_ON_TOOL') return { label: 'Waiting on tool', tone: 'warning', live: true };
  const last = turns.at(-1);
  if (!last) return { label: 'No turns yet', tone: 'neutral', live: false };
  if (last.error) return { label: 'Errored', tone: 'danger', live: false };
  if (last.rootStart && !last.rootEnd) return { label: 'In progress', tone: 'primary', live: false };
  return { label: 'Completed', tone: 'success', live: false };
}

/* ------------------------------------------------------------------------------------------------
 * State snapshots
 * --------------------------------------------------------------------------------------------- */

export interface StateEntry {
  key: string;
  value: unknown;
  /** Written during the turn in question (design: green `+ key` row). */
  changed: boolean;
  /** Didn't exist before this turn. */
  added: boolean;
}

/** Replays every `state_update` up to and including `turn`, flagging keys written during it. */
export function stateAfterTurn(preamble: IndexedEvent[], turns: Turn[], turnIndex: number): StateEntry[] {
  const values = new Map<string, unknown>();
  const apply = (items: IndexedEvent[]) => {
    for (const { event } of items) if (event.type === 'state_update') values.set(event.variableName, event.afterValue);
  };
  apply(preamble);
  for (let i = 0; i < turnIndex; i++) apply(turns[i].events);
  const before = new Set(values.keys());
  const changed = new Set<string>();
  const turn = turns[turnIndex];
  if (turn) {
    for (const { event } of turn.events) {
      if (event.type === 'state_update') {
        values.set(event.variableName, event.afterValue);
        changed.add(event.variableName);
      }
    }
  }
  return Array.from(values.entries()).map(([key, value]) => ({
    key,
    value,
    changed: changed.has(key),
    added: changed.has(key) && !before.has(key)
  }));
}

/** Final state across the whole conversation (Trace/X-Ray rails). */
export function finalState(events: RichEvent[]): StateUpdateTimelineEvent[] {
  const byKey = new Map<string, StateUpdateTimelineEvent>();
  for (const e of events) if (e.type === 'state_update') byKey.set(e.variableName, e);
  return Array.from(byKey.values());
}

/* ------------------------------------------------------------------------------------------------
 * "Where time went" — honest breakdown of one turn's root latency.
 * --------------------------------------------------------------------------------------------- */

export interface TimeBreakdown {
  totalMs: number;
  toolMs: number;
  toolCount: number;
  subagentMs: number;
  subagentCount: number;
  /** Root agent's own model calls + platform overhead (not separable with today's traces). */
  otherMs: number;
}

function sumTools(nodes: ActivityNode[]): number {
  return nodes.reduce((acc, n) => {
    if (n.kind === 'tool_call') return acc + (n.event.latencyMs ?? 0);
    if (n.kind === 'delegation') return acc + sumTools(n.children);
    return acc;
  }, 0);
}

function countTools(nodes: ActivityNode[]): number {
  return nodes.reduce((acc, n) => acc + (n.kind === 'tool_call' ? 1 : n.kind === 'delegation' ? countTools(n.children) : 0), 0);
}

export function timeBreakdown(turn: Turn): TimeBreakdown | null {
  if (!turn.rootEnd || turn.rootEnd.latencyMs == null) return null;
  const totalMs = turn.rootEnd.latencyMs;
  let toolMs = 0;
  let toolCount = 0;
  let subagentMs = 0;
  let subagentCount = 0;

  const tree = turnActivity(turn);
  toolMs = sumTools(tree);
  toolCount = countTools(tree);
  for (const node of tree) {
    if (node.kind !== 'delegation') continue;
    subagentCount += 1;
    const own = (node.end?.latencyMs ?? 0) - sumTools(node.children);
    subagentMs += Math.max(0, own);
  }
  const otherMs = Math.max(0, totalMs - toolMs - subagentMs);
  return { totalMs, toolMs, toolCount, subagentMs, subagentCount, otherMs };
}

/* ------------------------------------------------------------------------------------------------
 * Agents involved
 * --------------------------------------------------------------------------------------------- */

export interface AgentInvolvement {
  key: string;
  name: string;
  root: boolean;
  count: number;
}

export function agentsInvolved(turns: Turn[], rootName: string): AgentInvolvement[] {
  const out = new Map<string, AgentInvolvement>();
  out.set('__root', { key: '__root', name: rootName, root: true, count: turns.length });
  for (const turn of turns) {
    for (const { event } of turn.events) {
      if (event.type === 'agent_invocation_start' && !event.isRoot) {
        const key = event.agentSlug ?? event.agentName ?? 'subagent';
        const prev = out.get(key);
        out.set(key, {
          key,
          name: event.agentName ?? event.agentSlug ?? 'Subagent',
          root: false,
          count: (prev?.count ?? 0) + 1
        });
      }
    }
  }
  return Array.from(out.values());
}
