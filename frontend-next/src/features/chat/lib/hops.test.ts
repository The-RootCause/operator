import { describe, expect, test } from 'bun:test';
import { EMPTY_TURN, appendToken, finishTurn, startHop, toAgentRef } from './hops';
import { parseErrorEvent, parseHopCapEvent, parseRoutingStreamEvent } from '../api';

const desk = { id: '1', slug: 'front-desk', name: 'Front desk' };
const billing = { id: '2', slug: 'billing', name: 'Billing' };

describe('turn hops', () => {
  test('each hop with text becomes a reply attributed to its agent', () => {
    let turn = startHop(EMPTY_TURN, desk);
    turn = appendToken(turn, 'Let me get ');
    turn = appendToken(turn, 'billing.');
    turn = startHop(turn, billing);
    turn = appendToken(turn, 'Your invoice is on its way.');
    expect(finishTurn(turn, 'Let me get billing.\n\nYour invoice is on its way.')).toEqual([
      { agent: desk, text: 'Let me get billing.' },
      { agent: billing, text: 'Your invoice is on its way.' }
    ]);
  });

  test('a hop without text (a direct transfer) adds no empty reply', () => {
    let turn = startHop(EMPTY_TURN, desk);
    turn = startHop(turn, billing);
    turn = appendToken(turn, 'Hi, billing here.');
    expect(finishTurn(turn, 'Hi, billing here.')).toEqual([
      { agent: billing, text: 'Hi, billing here.' }
    ]);
  });

  test('falls back to fullResponse when nothing streamed, and works without agent events', () => {
    expect(finishTurn(EMPTY_TURN, 'Hello')).toEqual([{ agent: null, text: 'Hello' }]);
    expect(finishTurn(appendToken(EMPTY_TURN, 'Hi'), 'Hi')).toEqual([{ agent: null, text: 'Hi' }]);
    expect(finishTurn(EMPTY_TURN, '')).toEqual([]);
  });

  test('toAgentRef normalizes SSE payloads', () => {
    expect(toAgentRef({ id: '2', slug: 'billing', name: 'Billing' })).toEqual(billing);
    expect(toAgentRef({ slug: 'billing' })).toEqual({ id: null, slug: 'billing', name: null });
    expect(toAgentRef({})).toBeNull();
    expect(toAgentRef('x')).toBeNull();
  });
});

describe('routing SSE parsing', () => {
  test('agent, transfer and return payloads', () => {
    expect(parseRoutingStreamEvent('agent', JSON.stringify({ agent: billing, hop: 2 }))).toEqual({
      type: 'agent',
      agent: billing,
      hop: 2
    });
    expect(
      parseRoutingStreamEvent(
        'agent_transfer',
        JSON.stringify({
          from: desk,
          to: billing,
          reason: 'invoice',
          capped: false,
          oneShot: false
        })
      )
    ).toEqual({
      type: 'agent_transfer',
      from: desk,
      to: billing,
      reason: 'invoice',
      capped: false,
      oneShot: false
    });
    expect(
      parseRoutingStreamEvent(
        'agent_return',
        JSON.stringify({ from: billing, to: desk, reason: '', oneShot: true })
      )
    ).toEqual({
      type: 'agent_return',
      from: billing,
      to: desk,
      reason: null,
      capped: false,
      oneShot: true
    });
    expect(parseRoutingStreamEvent('agent', 'not json')).toBeNull();
  });
});

describe('hop cap and error SSE payloads', () => {
  const billingRef = { id: 'a1', slug: 'billing', name: 'Billing' };

  test('hop_cap_reached parses, malformed is null', () => {
    expect(parseHopCapEvent(JSON.stringify({ hops: 4, maxHops: 4, agent: billingRef, fallback: true }))).toEqual({
      type: 'hop_cap_reached',
      hops: 4,
      maxHops: 4,
      agent: billingRef,
      fallback: true
    });
    expect(parseHopCapEvent('{}')).toBeNull();
    expect(parseHopCapEvent('nope')).toBeNull();
  });

  test('error carries the failing hop agent when present', () => {
    expect(parseErrorEvent(JSON.stringify({ message: 'boom', agent: billingRef, hop: 2 }))).toEqual({
      type: 'error',
      message: 'boom',
      agent: billingRef,
      hop: 2
    });
    expect(parseErrorEvent(JSON.stringify({ message: 'boom' }))).toEqual({ type: 'error', message: 'boom', agent: null });
    expect(parseErrorEvent('plain text')).toEqual({ type: 'error', message: 'plain text' });
  });
});
