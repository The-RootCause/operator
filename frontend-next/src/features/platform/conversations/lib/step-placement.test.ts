/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { MessageTimelineEvent } from '@/types/platform';
import type { ActivityNode } from './timeline-nesting';
import { placeSteps, stepCountLabel } from './step-placement';

const at = (s: number) => new Date(Date.UTC(2026, 0, 1, 0, 0, s)).toISOString();

const tool = (s: number, name = 'lookup'): ActivityNode => ({
  kind: 'tool_call',
  event: { type: 'tool_call', timestamp: at(s), traceId: `t${s}`, parentTraceId: null, toolName: name, arguments: {}, result: {}, latencyMs: 10, error: null }
});

const state = (s: number): ActivityNode => ({
  kind: 'state_update',
  event: { type: 'state_update', timestamp: at(s), traceId: null, parentTraceId: null, variableName: 'k', beforeValue: null, afterValue: 1 } as never
});

const delegation = (s: number): ActivityNode => ({
  kind: 'delegation',
  start: { type: 'agent_invocation_start', timestamp: at(s), isRoot: false } as never,
  end: null,
  children: []
});

const reply = (s: number, id = `r${s}`): MessageTimelineEvent => ({
  type: 'message',
  timestamp: at(s),
  messageId: id,
  role: 'assistant',
  content: `reply ${s}`
});

const shape = (segments: ReturnType<typeof placeSteps>) =>
  segments.map((s) => (s.kind === 'reply' ? `reply:${s.reply.messageId}` : `steps:${s.nodes.length}`));

describe('placeSteps', () => {
  test('steps that ran before the reply sit above it, grouped', () => {
    expect(shape(placeSteps([tool(1), tool(2)], [reply(3)]))).toEqual(['steps:2', 'reply:r3']);
  });

  test('steps that ran after the reply sit below it', () => {
    expect(shape(placeSteps([state(5)], [reply(3)]))).toEqual(['reply:r3', 'steps:1']);
  });

  test('a preface before a hand-off splits the steps around it', () => {
    expect(shape(placeSteps([tool(1), delegation(4), tool(6)], [reply(2), reply(7)]))).toEqual([
      'steps:1',
      'reply:r2',
      'steps:2',
      'reply:r7'
    ]);
  });

  test('a step and a reply at the same instant: the step first', () => {
    expect(shape(placeSteps([tool(3)], [reply(3)]))).toEqual(['steps:1', 'reply:r3']);
  });

  test('no steps or no replies', () => {
    expect(shape(placeSteps([], [reply(1), reply(2)]))).toEqual(['reply:r1', 'reply:r2']);
    expect(shape(placeSteps([tool(1)], []))).toEqual(['steps:1']);
    expect(placeSteps([], [])).toEqual([]);
  });

  test('labels', () => {
    expect(stepCountLabel(1)).toBe('1 step');
    expect(stepCountLabel(3)).toBe('3 steps');
  });
});
