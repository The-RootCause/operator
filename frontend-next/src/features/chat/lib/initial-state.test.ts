/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { StateVariableSummary } from '@/types/platform';
import {
  clockPinRequest,
  EMPTY_CLOCK_PIN,
  initialStateDraft,
  isClockField,
  parseInitialState
} from './initial-state';

const decl = (key: string, type: string, defaultValue: unknown = null): StateVariableSummary => ({
  id: key,
  environmentId: 'env',
  key,
  type,
  description: null,
  defaultValue,
  createdAt: '',
  updatedAt: ''
});
const declarations = [decl('tier', 'NUMBER', 1), decl('customer_name', 'STRING')];

describe('initialStateDraft', () => {
  test('prefills declared keys (sorted) with their defaults', () => {
    expect(JSON.parse(initialStateDraft(declarations))).toEqual({ customer_name: null, tier: 1 });
    expect(initialStateDraft([])).toBe('{}');
  });
});

describe('parseInitialState', () => {
  test('blank is an empty state; a valid object passes, undeclared keys and nulls included', () => {
    expect(parseInitialState('  ', declarations)).toEqual({ ok: true, state: {} });
    expect(
      parseInitialState('{"tier":3,"extra":{"a":1},"customer_name":null}', declarations)
    ).toEqual({
      ok: true,
      state: { tier: 3, extra: { a: 1 }, customer_name: null }
    });
  });

  test('rejects bad JSON, non-objects, bad keys and wrong declared types', () => {
    expect(parseInitialState('{', declarations).ok).toBe(false);
    expect(parseInitialState('[1]', declarations)).toEqual({
      ok: false,
      error: 'Initial state must be a JSON object of { key: value }.'
    });
    const badKey = parseInitialState('{"1x":1}', declarations);
    expect(badKey.ok === false && badKey.error).toContain('"1x"');
    expect(parseInitialState('{"tier":"gold"}', declarations)).toEqual({
      ok: false,
      error: '"tier" is declared as NUMBER.'
    });
  });

  test('enforces the size cap', () => {
    const big = JSON.stringify({ blob: 'x'.repeat(70_000) });
    expect(parseInitialState(big, declarations).ok).toBe(false);
  });
});

describe('clockPinRequest', () => {
  test('no pin by default', () => {
    expect(clockPinRequest(EMPTY_CLOCK_PIN)).toEqual({ ok: true, request: {} });
  });
  test('override becomes a UTC ISO instant; frozen is sent only when on', () => {
    const local = '2030-01-02T03:04:05';
    const parsed = clockPinRequest({ override: local, frozen: true });
    expect(parsed).toEqual({
      ok: true,
      request: { clockOverride: new Date(local).toISOString(), clockFrozen: true }
    });
    expect(clockPinRequest({ override: '', frozen: true })).toEqual({
      ok: true,
      request: { clockFrozen: true }
    });
  });
  test('invalid date is a client-side error', () => {
    expect(clockPinRequest({ override: 'not a date', frozen: false }).ok).toBe(false);
  });
  test('clock 400 fields are recognised', () => {
    expect(isClockField('clockOverride')).toBe(true);
    expect(isClockField('clockFrozen')).toBe(true);
    expect(isClockField('state.x')).toBe(false);
  });
});
