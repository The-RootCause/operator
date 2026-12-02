// Span tree for the Trace tab: one `turn` span per turn, the root agent's invocation
// under it, and delegations / tool calls / KB retrievals / state writes nested beneath using the
// same stack reconstruction `timeline-nesting.ts` already does. Durations only exist where the
// backend genuinely recorded a start AND an end (root/delegation start+end pairs, tool calls'
// `started_at + latency_ms`); KB retrievals and state writes are instants (`endMs === null`) and
// render as ticks, never as bars with an invented width. There are no per-LLM-call spans — the
// backend traces a root turn as ONE `LLM_CALL` row, so the design's `llm gpt-4o-mini` rows have no
// honest equivalent here.

import type { TimelineEvent } from '@/types/platform';
import type { ActivityNode } from './timeline-nesting';
import { ts } from './format';
import { replyCheckSummary } from './reply-check';
import { turnActivity, type RichEvent, type Turn } from './turns';

export type SpanKind = 'turn' | 'agent' | 'delegation' | 'tool' | 'kb' | 'state' | 'routing' | 'check';

export interface Span {
  id: string;
  kind: SpanKind;
  label: string;
  startMs: number;
  /** `null` = an instant (no recorded duration). */
  endMs: number | null;
  /** Open span — start recorded, end never arrived (in-flight or crashed mid-delegation). */
  open: boolean;
  depth: number;
  error: string | null;
  parentLabel: string | null;
  input: unknown;
  output: unknown;
  /** Underlying raw events (start/end pair, or the single event). */
  events: RichEvent[];
  traceId: string | null;
  children: Span[];
}

export function spanDuration(span: Span): number | null {
  return span.endMs === null ? null : Math.max(0, span.endMs - span.startMs);
}

function eventIdentityIndex(events: RichEvent[]): Map<RichEvent, number> {
  const map = new Map<RichEvent, number>();
  events.forEach((e, i) => map.set(e, i));
  return map;
}

/**
 * Builds the span tree for the given turns, plus `eventSpan` — global event index → id of the span
 * that "owns" it (used to sync the Event history list with the selected span; message events map
 * to their turn's agent span, or the turn span when there's no root invocation).
 */
export function buildSpans(
  allEvents: RichEvent[],
  turns: Turn[]
): { roots: Span[]; eventSpan: Map<number, string> } {
  const indexOf = eventIdentityIndex(allEvents);
  const eventSpan = new Map<number, string>();
  const own = (span: Span) => {
    for (const e of span.events) {
      const i = indexOf.get(e);
      if (i !== undefined) eventSpan.set(i, span.id);
    }
  };

  const fromNode = (node: ActivityNode, depth: number, parentLabel: string, turnEnd: number): Span => {
    if (node.kind === 'delegation') {
      const name = node.start.agentSlug ?? node.start.agentName ?? 'subagent';
      const label = `delegate ${name}`;
      const span: Span = {
        id: `delegation:${node.start.traceId}:${node.start.timestamp}`,
        kind: 'delegation',
        label,
        startMs: ts(node.start.timestamp),
        endMs: node.end ? ts(node.end.timestamp) : turnEnd,
        open: !node.end,
        depth,
        error: node.end?.error ?? null,
        parentLabel,
        input: node.start.input,
        output: node.end?.output,
        events: node.end ? [node.start, node.end] : [node.start],
        traceId: node.start.traceId,
        children: []
      };
      span.children = node.children.map((c) => fromNode(c, depth + 1, label, span.endMs ?? turnEnd));
      own(span);
      return span;
    }
    const e = node.event as TimelineEvent;
    let span: Span;
    if (node.kind === 'tool_call') {
      const ev = node.event;
      const start = ts(ev.timestamp);
      span = {
        id: `tool:${ev.traceId}`,
        kind: 'tool',
        label: `tool ${ev.toolName ?? 'unknown'}`,
        startMs: start,
        endMs: ev.latencyMs != null ? start + ev.latencyMs : null,
        open: false,
        depth,
        error: ev.error,
        parentLabel,
        input: ev.arguments,
        output: ev.result,
        events: [e],
        traceId: ev.traceId,
        children: []
      };
    } else if (node.kind === 'kb_retrieval') {
      const ev = node.event;
      span = {
        id: `kb:${ev.traceId}`,
        kind: 'kb',
        label: `retrieval ${ev.sourceCount} source${ev.sourceCount === 1 ? '' : 's'}`,
        startMs: ts(ev.timestamp),
        endMs: null,
        open: false,
        depth,
        error: null,
        parentLabel,
        input: undefined,
        output: ev.sources,
        events: [e],
        traceId: ev.traceId,
        children: []
      };
    } else if (node.kind === 'routing') {
      const ev = node.event;
      const to = ev.toAgentSlug ?? ev.toAgentName ?? 'agent';
      span = {
        id: `routing:${ev.traceId}`,
        kind: 'routing',
        label: ev.type === 'agent_transfer' ? `transfer ${to}` : `return ${to}`,
        startMs: ts(ev.timestamp),
        endMs: null,
        open: false,
        depth,
        error: null,
        parentLabel,
        input: { from: ev.fromAgentSlug ?? ev.fromAgentName, reason: ev.reason },
        output: { to: ev.toAgentSlug ?? ev.toAgentName, capped: ev.capped, oneShot: ev.oneShot, reset: ev.reset },
        events: [e],
        traceId: ev.traceId,
        children: []
      };
    } else if (node.kind === 'reply_check') {
      const ev = node.event;
      const start = ts(ev.timestamp);
      span = {
        id: `check:${ev.traceId}`,
        kind: 'check',
        label: replyCheckSummary(ev),
        startMs: start,
        endMs: ev.latencyMs != null ? start + ev.latencyMs : null,
        open: false,
        depth,
        error: null,
        parentLabel,
        input: { checks: ev.checks, violations: ev.violations },
        output: { outcome: ev.outcome, attempts: ev.attempts, finalViolations: ev.finalViolations },
        events: [e],
        traceId: ev.traceId,
        children: []
      };
    } else if (node.kind === 'hop_cap') {
      const ev = node.event;
      span = {
        id: `hop_cap:${ev.traceId}:${ev.timestamp}`,
        kind: 'routing',
        label: `hop cap ${ev.hops}/${ev.maxHops}`,
        startMs: ts(ev.timestamp),
        endMs: null,
        open: false,
        depth,
        error: null,
        parentLabel,
        input: { agent: ev.agentSlug ?? ev.agentName },
        output: { hops: ev.hops, maxHops: ev.maxHops, fallback: ev.fallback },
        events: [e],
        traceId: ev.traceId,
        children: []
      };
    } else {
      const ev = node.event;
      span = {
        id: `state:${ev.variableName}:${ev.timestamp}`,
        kind: 'state',
        label: `state.set ${ev.variableName}`,
        startMs: ts(ev.timestamp),
        endMs: null,
        open: false,
        depth,
        error: null,
        parentLabel,
        input: ev.beforeValue,
        output: ev.afterValue,
        events: [e],
        traceId: null,
        children: []
      };
    }
    own(span);
    return span;
  };

  const roots = turns.map((turn): Span => {
    const turnSpan: Span = {
      id: `turn:${turn.index}`,
      kind: 'turn',
      label: `turn ${turn.index + 1}`,
      startMs: turn.startMs,
      endMs: turn.endMs,
      open: false,
      depth: 0,
      error: turn.error,
      parentLabel: null,
      input: turn.userMessage?.content,
      output: turn.replies.at(-1)?.content,
      events: turn.events.filter(({ event }) => event.type === 'message').map(({ event }) => event),
      traceId: null,
      children: []
    };
    const activity = turnActivity(turn);
    if (turn.rootStart) {
      // One agent span per turn; after a transfer/return it covers every hop (`agent desk → billing`).
      const names = (turn.hops.length > 0 ? turn.hops : [turn.rootStart]).map((h) => h.agentSlug ?? h.agentName ?? 'agent');
      const label = `agent ${names.filter((n, i) => i === 0 || n !== names[i - 1]).join(' → ')}`;
      const agentSpan: Span = {
        id: `agent:${turn.rootStart.traceId}`,
        kind: 'agent',
        label,
        startMs: ts(turn.rootStart.timestamp),
        endMs: turn.rootEnd ? ts(turn.rootEnd.timestamp) : turn.endMs,
        open: !turn.rootEnd,
        depth: 1,
        error: turn.rootEnd?.error ?? null,
        parentLabel: turnSpan.label,
        input: turn.rootStart.input,
        output: turn.rootEnd?.output,
        events: [turn.rootStart, ...(turn.rootEnd ? [turn.rootEnd] : [])],
        traceId: turn.rootStart.traceId,
        children: []
      };
      agentSpan.children = activity.map((n) => fromNode(n, 2, label, agentSpan.endMs ?? turn.endMs));
      turnSpan.children = [agentSpan];
      own(agentSpan);
      // Messages sync to the agent span (the turn's "work"), not the bare turn wrapper.
      for (const { event, index } of turn.events) if (event.type === 'message') eventSpan.set(index, agentSpan.id);
    } else {
      turnSpan.children = activity.map((n) => fromNode(n, 1, turnSpan.label, turn.endMs));
      own(turnSpan);
    }
    return turnSpan;
  });

  return { roots, eventSpan };
}

export function flattenSpans(roots: Span[], collapsed: Set<string>): Span[] {
  const out: Span[] = [];
  const walk = (s: Span) => {
    out.push(s);
    if (!collapsed.has(s.id)) s.children.forEach(walk);
  };
  roots.forEach(walk);
  return out;
}

export function findSpan(roots: Span[], id: string | null): Span | null {
  if (!id) return null;
  const stack = [...roots];
  while (stack.length) {
    const s = stack.pop()!;
    if (s.id === id) return s;
    stack.push(...s.children);
  }
  return null;
}
