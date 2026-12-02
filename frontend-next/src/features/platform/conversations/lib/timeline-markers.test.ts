/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type {
  ConversationInitTimelineEvent,
  HandoffTimelineEvent,
  TimelineEvent
} from '@/types/platform';
import { groupTurns, turnActivity } from './turns';
import { eventLabel, logLine, railTitle } from './xray-events';
import { EVENT_CATEGORY, eventGlyph, eventTitle } from '../components/conversation-ui';
import { factsOf } from '../components/debug-events-view';

const at = (s: number) => new Date(Date.UTC(2026, 0, 1, 0, 0, s)).toISOString();

// Shapes exactly as `ConversationService` emits them (`TimelineEvent.ConversationInitEvent` /
// `TimelineEvent.HandoffEvent`).
const init: ConversationInitTimelineEvent = {
  type: 'conversation_init',
  timestamp: at(0),
  traceId: '00000000-0000-0000-0000-000000000001',
  metadata: { environmentId: 'env-1', branch: 'main' }
};
const requested: HandoffTimelineEvent = {
  type: 'handoff',
  timestamp: at(3),
  handoffId: 'h1',
  kind: 'requested',
  detail: null
};
const relayFailed: HandoffTimelineEvent = {
  ...requested,
  timestamp: at(4),
  kind: 'relay_failed',
  detail: { error: 'timeout' }
};

describe('conversation_init and handoff are first-class timeline events', () => {
  const events: TimelineEvent[] = [
    init,
    { type: 'message', timestamp: at(1), messageId: 'u1', role: 'user', content: 'I need a human' },
    {
      type: 'message',
      timestamp: at(2),
      messageId: 'a1',
      role: 'assistant',
      content: 'Connecting you.'
    },
    requested,
    relayFailed
  ];

  test('conversation_init is the preamble; handoff markers stay in their turn but are not activity steps', () => {
    const { preamble, turns } = groupTurns(events);
    expect(preamble.map(({ event }) => event.type)).toEqual(['conversation_init']);
    expect(turns).toHaveLength(1);
    expect(turns[0].events.filter(({ event }) => event.type === 'handoff')).toHaveLength(2);
    expect(turnActivity(turns[0])).toHaveLength(0);
  });

  test('trace / x-ray labels', () => {
    expect(eventLabel(init)).toBe('Conversation started');
    expect(eventLabel(relayFailed)).toBe('Human handoff — relay failed');
    expect(railTitle(init)).toBe('Conversation started');
    expect(railTitle(requested)).toBe('Human handoff requested');
    expect(logLine(requested)).toStartWith('Human handoff requested at ');
    expect(logLine(init)).toStartWith('Conversation started at ');
  });

  test('events view: lifecycle category, titles and tones', () => {
    expect(EVENT_CATEGORY.conversation_init).toBe('LIFECYCLE');
    expect(EVENT_CATEGORY.handoff).toBe('LIFECYCLE');
    expect(eventTitle(init)).toBe('Conversation started');
    expect(eventTitle(relayFailed)).toBe('Human handoff relay failed');
    expect(eventGlyph(requested).className).toBe('text-success');
    expect(eventGlyph(relayFailed).className).toBe('text-danger');
    expect(eventGlyph(init).className).toBe('text-ink-4');
  });

  test('events view facts: init metadata and handoff kind / agent / error', () => {
    expect(factsOf(init)).toContainEqual(['branch', 'main']);
    expect(factsOf(init)).toContainEqual(['Trace', init.traceId]);
    const started: HandoffTimelineEvent = {
      ...requested,
      kind: 'started',
      detail: { agent: { id: 'a', name: 'Sam' } }
    };
    expect(factsOf(started)).toContainEqual(['Human agent', 'Sam']);
    expect(factsOf(relayFailed)).toContainEqual(['Handoff', 'relay failed']);
    expect(factsOf(relayFailed)).toContainEqual(['Error', 'timeout']);
    expect(factsOf(relayFailed)).toContainEqual(['Handoff id', 'h1']);
  });

  test('an unknown future handoff kind still renders', () => {
    const future: HandoffTimelineEvent = { ...requested, kind: 'transferred_queue' };
    expect(eventTitle(future)).toBe('Human handoff transferred queue');
    expect(railTitle(future)).toBe('Human handoff transferred queue');
  });
});
