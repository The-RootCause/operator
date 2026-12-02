/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { readBooleanPreference, SHOW_STEPS_KEY, writeBooleanPreference } from './transcript-preferences';

function memoryStore() {
  const map = new Map<string, string>();
  return { getItem: (k: string) => map.get(k) ?? null, setItem: (k: string, v: string) => void map.set(k, v) };
}

const throwing = {
  getItem: () => {
    throw new Error('SecurityError');
  },
  setItem: () => {
    throw new Error('QuotaExceededError');
  }
};

describe('transcript preferences', () => {
  test('round-trips a boolean', () => {
    const store = memoryStore();
    expect(readBooleanPreference(SHOW_STEPS_KEY, true, store)).toBe(true);
    writeBooleanPreference(SHOW_STEPS_KEY, false, store);
    expect(readBooleanPreference(SHOW_STEPS_KEY, true, store)).toBe(false);
  });

  test('falls back on missing, garbage or throwing storage', () => {
    const store = memoryStore();
    store.setItem(SHOW_STEPS_KEY, 'yes');
    expect(readBooleanPreference(SHOW_STEPS_KEY, true, store)).toBe(true);
    expect(readBooleanPreference(SHOW_STEPS_KEY, false, throwing)).toBe(false);
    expect(() => writeBooleanPreference(SHOW_STEPS_KEY, true, throwing)).not.toThrow();
    expect(readBooleanPreference(SHOW_STEPS_KEY, true, null)).toBe(true);
  });
});
