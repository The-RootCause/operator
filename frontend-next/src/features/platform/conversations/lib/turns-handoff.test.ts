/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { groupTurns, turnActivity, type RichEvent } from './turns';

const at = (s: number) => new Date(Date.UTC(2026, 0, 1, 0, 0, s)).toISOString();

describe('human handoff events in turns', () => {
  const events: RichEvent[] = [
    { type: 'message', timestamp: at(1), messageId: 'u1', role: 'user', content: 'I need a human' },
    { type: 'message', timestamp: at(2), messageId: 'a1', role: 'assistant', content: 'Connecting you.' },
    { type: 'handoff', timestamp: at(3), handoffId: 'h1', kind: 'requested', detail: null },
    { type: 'message', timestamp: at(4), messageId: 'n1', role: 'handoff', content: 'Connecting you to Sam…' },
    { type: 'message', timestamp: at(5), messageId: 'u2', role: 'user', content: 'hello?', metadata: { handoff: { relayed: true } } },
    { type: 'handoff', timestamp: at(6), handoffId: 'h1', kind: 'started', detail: { agent: { name: 'Sam' } } },
    {
      type: 'message',
      timestamp: at(7),
      messageId: 'h2',
      role: 'human_agent',
      content: 'Hi, I am Sam',
      metadata: { humanAgent: { name: 'Sam' }, attachments: [{ url: 'https://x.test/a.png', mimeType: 'image/png' }] }
    }
  ];

  test('handoff markers are never activity steps; human agent messages stay in their turn', () => {
    const { turns } = groupTurns(events);
    expect(turns).toHaveLength(2);
    expect(turnActivity(turns[0])).toHaveLength(0);
    expect(turns[0].replies.map((r) => r.role)).toEqual(['assistant', 'handoff']);
    expect(turns[1].userMessage?.metadata?.handoff?.relayed).toBe(true);
    expect(turns[1].replies.map((r) => r.role)).toEqual(['human_agent']);
    expect(turns[1].events.filter(({ event }) => event.type === 'handoff')).toHaveLength(1);
  });
});
