import { describe, expect, test } from 'bun:test';
import type { AgentRoutingTimelineEvent, TimelineEvent } from '@/types/platform';
import {
  agentLabel,
  deriveConversation,
  handlingAgent,
  hopCapSummary,
  hopCapTitle,
  routingFlags,
  routingStreamSummary,
  routingSummary,
  routingTitle,
  stateFromEvents
} from './routing';
import { groupTurns, turnActivity, type RichEvent } from './turns';
import { buildSpans } from './spans';

const t = (s: number) => new Date(Date.UTC(2026, 0, 1, 0, 0, s)).toISOString();

function routing(
  type: 'agent_transfer' | 'agent_return',
  s: number,
  extra: Partial<AgentRoutingTimelineEvent> = {}
): AgentRoutingTimelineEvent {
  return {
    type,
    timestamp: t(s),
    traceId: `r${s}`,
    parentTraceId: null,
    fromAgentId: '1',
    fromAgentSlug: 'front-desk',
    fromAgentName: 'Front desk',
    toAgentId: '2',
    toAgentSlug: 'billing',
    toAgentName: 'Billing',
    reason: null,
    capped: false,
    oneShot: false,
    reset: false,
    ...extra
  };
}

const rootStart = (s: number, name: string, slug: string): TimelineEvent => ({
  type: 'agent_invocation_start',
  timestamp: t(s),
  traceId: `a${s}`,
  parentTraceId: null,
  agentId: slug,
  agentSlug: slug,
  agentName: name,
  isRoot: true,
  input: { message: 'hi' }
});
const rootEnd = (s: number, name: string, slug: string, latencyMs: number): TimelineEvent => ({
  type: 'agent_invocation_end',
  timestamp: t(s),
  traceId: `a${s}`,
  parentTraceId: null,
  agentId: slug,
  agentSlug: slug,
  agentName: name,
  isRoot: true,
  latencyMs,
  output: null,
  error: null
});
const message = (
  s: number,
  role: string,
  content: string,
  agent?: { name: string; slug: string }
): TimelineEvent => ({
  type: 'message',
  timestamp: t(s),
  messageId: `m${s}`,
  role,
  content,
  agentName: agent?.name ?? null,
  agentSlug: agent?.slug ?? null,
  agentId: agent?.slug ?? null
});

const desk = { name: 'Front desk', slug: 'front-desk' };
const billing = { name: 'Billing', slug: 'billing' };

/** Turn 1: desk prefaces, transfers to billing, billing answers. Turn 2: billing (sticky) answers. */
const events: RichEvent[] = [
  rootStart(1, desk.name, desk.slug),
  message(2, 'user', 'where is my invoice?'),
  message(3, 'assistant', 'Let me get billing.', desk),
  routing('agent_transfer', 4, { reason: 'invoice' }),
  rootEnd(4, desk.name, desk.slug, 3000),
  rootStart(5, billing.name, billing.slug),
  {
    type: 'tool_call',
    timestamp: t(6),
    traceId: 't6',
    parentTraceId: 'a5',
    toolName: 'lookup_invoice',
    arguments: {},
    result: { ok: true },
    latencyMs: 100,
    error: null,
    agentId: 'billing',
    agentSlug: 'billing',
    agentName: 'Billing'
  },
  message(7, 'assistant', 'It is on its way.', billing),
  rootEnd(7, billing.name, billing.slug, 2000),
  {
    type: 'state_update',
    timestamp: t(7),
    variableName: 'invoice',
    beforeValue: null,
    afterValue: 'sent'
  },
  rootStart(10, billing.name, billing.slug),
  message(10, 'user', 'thanks'),
  message(11, 'assistant', 'Anytime.', billing),
  rootEnd(11, billing.name, billing.slug, 900)
];

describe('routing labels', () => {
  test('titles, flags and summaries', () => {
    expect(routingTitle(routing('agent_transfer', 1))).toBe('Transferred to Billing');
    expect(routingTitle(routing('agent_transfer', 1, { capped: true }))).toBe(
      'Transfer to Billing stopped by the hop cap'
    );
    expect(routingTitle(routing('agent_return', 1, { toAgentName: 'Front desk' }))).toBe(
      'Returned to Front desk'
    );
    expect(
      routingTitle(routing('agent_return', 1, { toAgentName: 'Front desk', reset: true }))
    ).toBe('Reset to Front desk');
    expect(routingSummary(routing('agent_transfer', 1, { reason: 'invoice' }))).toBe(
      'Transferred to Billing — invoice'
    );
    expect(routingFlags(routing('agent_return', 1, { oneShot: true, capped: true }))).toEqual([
      'hop cap',
      'one-shot'
    ]);
    expect(routingStreamSummary('return', { to: { name: 'Front desk' }, oneShot: true })).toBe(
      'Returned to Front desk (one-shot)'
    );
    expect(routingStreamSummary('transfer', { to: { slug: 'billing' }, reason: 'x' })).toBe(
      'Transferred to billing — x'
    );
  });

  test('agent labels fall back to slug, then the root agent', () => {
    expect(agentLabel({ name: null, slug: 'billing' })).toBe('billing');
    expect(agentLabel(null, 'Root')).toBe('Root');
    expect(handlingAgent({ agentName: null, agentSlug: null }, 'Front desk')).toBe('Front desk');
    expect(handlingAgent({ agentName: 'Billing' }, 'Front desk')).toBe('Billing');
  });
});

describe('turns with hops', () => {
  test("a transfer keeps the receiving agent's hop in the same turn", () => {
    const { turns } = groupTurns(events);
    expect(turns).toHaveLength(2);
    expect(turns[0].hops.map((h) => h.agentSlug)).toEqual(['front-desk', 'billing']);
    expect(turns[0].replies.map((r) => r.content)).toEqual([
      'Let me get billing.',
      'It is on its way.'
    ]);
    expect(turns[0].durationMs).toBe(5000);
    expect(turns[1].hops).toHaveLength(1);
    const activity = turnActivity(turns[0]);
    expect(activity.map((n) => n.kind)).toEqual(['routing', 'tool_call', 'state_update']);
  });

  test('a capped transfer does not merge the next turn', () => {
    const capped: RichEvent[] = [
      rootStart(1, desk.name, desk.slug),
      message(2, 'user', 'a'),
      routing('agent_transfer', 3, { capped: true }),
      rootEnd(3, desk.name, desk.slug, 10),
      rootStart(5, desk.name, desk.slug),
      message(6, 'user', 'b')
    ];
    expect(groupTurns(capped).turns).toHaveLength(2);
  });

  test('the trace span names every hop and holds the routing marker', () => {
    const { turns } = groupTurns(events);
    const { roots } = buildSpans(events, turns);
    const agentSpan = roots[0].children[0];
    expect(agentSpan.label).toBe('agent front-desk → billing');
    expect(agentSpan.children.map((c) => c.kind)).toContain('routing');
  });
});

describe('derived values', () => {
  test('counts and agents involved', () => {
    const derived = deriveConversation(events, desk);
    expect(derived.messages).toBe(5);
    expect(derived.userMessages).toBe(2);
    expect(derived.replies).toBe(3);
    expect(derived.toolCalls).toBe(1);
    expect(derived.transfers).toBe(1);
    expect(derived.returns).toBe(0);
    expect(derived.agents).toEqual([
      { key: 'front-desk', name: 'Front desk', role: 'root', count: 1 },
      { key: 'billing', name: 'Billing', role: 'transfer', count: 2 }
    ]);
  });

  test('final state replays state writes, removing nulls', () => {
    expect(
      stateFromEvents([
        {
          type: 'state_update',
          timestamp: t(1),
          variableName: 'a',
          beforeValue: null,
          afterValue: 1
        },
        {
          type: 'state_update',
          timestamp: t(2),
          variableName: 'b',
          beforeValue: null,
          afterValue: 'x'
        },
        {
          type: 'state_update',
          timestamp: t(3),
          variableName: 'a',
          beforeValue: 1,
          afterValue: null
        }
      ] as TimelineEvent[])
    ).toEqual({ b: 'x' });
  });
});

describe('hop cap labels', () => {
  test('title and fallback summary', () => {
    expect(hopCapTitle({ hops: 4, maxHops: 4 })).toBe('Hop limit reached (4/4)');
    expect(hopCapSummary({ hops: 4, maxHops: 4, fallback: false })).toBe('Hop limit reached (4/4)');
    expect(hopCapSummary({ hops: 4, maxHops: 4, fallback: true })).toBe('Hop limit reached (4/4) · fallback reply');
  });
});
