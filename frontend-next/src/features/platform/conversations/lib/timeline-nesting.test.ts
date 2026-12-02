/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { buildNestedActivity, type NonMessageEvent } from './timeline-nesting';
import type {
  AgentInvocationEndTimelineEvent,
  AgentInvocationStartTimelineEvent,
  ToolCallTimelineEvent
} from '@/types/platform';

function toolCall(overrides: Partial<ToolCallTimelineEvent> = {}): ToolCallTimelineEvent {
  return {
    type: 'tool_call',
    timestamp: '2026-01-01T00:00:00.000Z',
    traceId: 'trace-tool',
    parentTraceId: 'trace-root',
    toolName: 'get_booking',
    arguments: { bookingId: '123' },
    result: { status: 'CONFIRMED' },
    latencyMs: 120,
    error: null,
    ...overrides
  };
}

function start(overrides: Partial<AgentInvocationStartTimelineEvent> = {}): AgentInvocationStartTimelineEvent {
  return {
    type: 'agent_invocation_start',
    timestamp: '2026-01-01T00:00:01.000Z',
    traceId: 'trace-a',
    parentTraceId: 'trace-root',
    agentId: 'agent-1',
    agentSlug: 'booking-status-agent',
    agentName: 'Booking Status Agent',
    isRoot: false,
    input: { task: 'Check booking 123' },
    ...overrides
  };
}

function end(overrides: Partial<AgentInvocationEndTimelineEvent> = {}): AgentInvocationEndTimelineEvent {
  return {
    type: 'agent_invocation_end',
    timestamp: '2026-01-01T00:00:02.000Z',
    traceId: 'trace-a',
    parentTraceId: 'trace-root',
    agentId: 'agent-1',
    agentSlug: 'booking-status-agent',
    agentName: 'Booking Status Agent',
    isRoot: false,
    latencyMs: 1000,
    output: 'Booking 123 is confirmed.',
    error: null,
    ...overrides
  };
}

describe('buildNestedActivity', () => {
  test('flat run with no delegation returns each event as its own root leaf', () => {
    const events: NonMessageEvent[] = [toolCall(), toolCall({ traceId: 'trace-tool-2' })];

    const tree = buildNestedActivity(events);

    expect(tree).toHaveLength(2);
    expect(tree[0].kind).toBe('tool_call');
    expect(tree[1].kind).toBe('tool_call');
  });

  test('one level of nesting attaches a tool call made during delegation as its child', () => {
    const events: NonMessageEvent[] = [start(), toolCall(), end()];

    const tree = buildNestedActivity(events);

    expect(tree).toHaveLength(1);
    const node = tree[0];
    if (node.kind !== 'delegation') throw new Error('expected a delegation node');
    expect(node.start.agentSlug).toBe('booking-status-agent');
    expect(node.end).not.toBeNull();
    expect(node.end?.output).toBe('Booking 123 is confirmed.');
    expect(node.children).toHaveLength(1);
    expect(node.children[0].kind).toBe('tool_call');
  });

  test('sibling delegations do not nest inside each other', () => {
    const events: NonMessageEvent[] = [
      start({ traceId: 'trace-a' }),
      toolCall({ traceId: 'trace-a-tool' }),
      end({ traceId: 'trace-a' }),
      start({ traceId: 'trace-b', agentSlug: 'other-agent', agentName: 'Other Agent' }),
      end({ traceId: 'trace-b', agentSlug: 'other-agent', agentName: 'Other Agent' })
    ];

    const tree = buildNestedActivity(events);

    expect(tree).toHaveLength(2);
    expect(tree.every((node) => node.kind === 'delegation')).toBe(true);
    const [first, second] = tree as [import('./timeline-nesting').DelegationActivityNode, import('./timeline-nesting').DelegationActivityNode];
    expect(first.children).toHaveLength(1);
    expect(second.children).toHaveLength(0);
    expect(second.start.agentSlug).toBe('other-agent');
  });

  test('an unterminated in-progress delegation at the end of the array stays open with end=null', () => {
    const events: NonMessageEvent[] = [start({ traceId: 'trace-a' }), toolCall({ traceId: 'trace-a-tool' })];

    const tree = buildNestedActivity(events);

    expect(tree).toHaveLength(1);
    const node = tree[0];
    if (node.kind !== 'delegation') throw new Error('expected a delegation node');
    expect(node.end).toBeNull();
    expect(node.children).toHaveLength(1);
  });
});

describe('buildNestedActivity — hop cap marker', () => {
  test('a hop_cap_reached event is a top-level hop_cap node', () => {
    const hopCap: NonMessageEvent = {
      type: 'hop_cap_reached',
      timestamp: '2026-01-01T00:00:02.000Z',
      traceId: 'trace-root',
      agentId: 'a1',
      agentSlug: 'billing',
      agentName: 'Billing',
      hops: 4,
      maxHops: 4,
      fallback: true
    };
    const nodes = buildNestedActivity([toolCall(), hopCap]);
    expect(nodes.map((n) => n.kind)).toEqual(['tool_call', 'hop_cap']);
  });
});
