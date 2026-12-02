/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import {
  buildVariableSuggestions,
  suggestionsForPhase
} from '@/components/forms/fields/variable-autocomplete/variable-autocomplete';
import {
  describeClock,
  formatSystemValue,
  SYSTEM_VARIABLE_CHIPS,
  SYSTEM_VARIABLE_NAMES
} from './system-variables';

const CLOCK = {
  mode: 'wall' as const,
  pinned: false,
  frozen: false,
  override: null,
  now: '2030-01-02T03:04:05Z',
  wallNow: '2030-01-02T03:04:05Z',
  createdAt: '2030-01-01T00:00:00Z',
  timezone: 'UTC'
};

describe('system variables', () => {
  test('catalog mirrors the backend names', () => {
    expect(SYSTEM_VARIABLE_NAMES).toEqual([
      'vf_now',
      'vf_now_utc',
      'vf_date',
      'vf_time',
      'vf_weekday',
      'vf_timezone',
      'vf_epoch_ms',
      'conversation_id',
      'environment_id',
      'turn',
      'locale',
      'clock_pinned'
    ]);
    for (const chip of SYSTEM_VARIABLE_CHIPS) {
      expect(SYSTEM_VARIABLE_NAMES).toContain(chip.replace('system.', ''));
    }
  });

  test('template autocomplete always offers system.* in path phase', () => {
    const suggestions = suggestionsForPhase(buildVariableSuggestions([], [], []), 'path');
    const system = suggestions.filter((s) => s.group === 'system');
    expect(system.map((s) => s.label)).toContain('system.vf_now');
    expect(system.find((s) => s.label === 'system.turn')?.insertText).toBe('{{system.turn}}');
    expect(system).toHaveLength(SYSTEM_VARIABLE_NAMES.length);
  });

  test('clock description per mode', () => {
    expect(describeClock(CLOCK)).toBe('Wall clock');
    expect(
      describeClock({
        ...CLOCK,
        mode: 'frozen',
        pinned: true,
        frozen: true,
        override: '2030-01-02T03:04:05Z'
      })
    ).toBe('Frozen at 2030-01-02T03:04:05Z (replay pin)');
    expect(
      describeClock({ ...CLOCK, mode: 'advancing', pinned: true, override: '2030-01-02T03:04:05Z' })
    ).toContain('advancing with wall time');
  });

  test('value formatting', () => {
    expect(formatSystemValue(null)).toBe('null');
    expect(formatSystemValue('x')).toBe('x');
    expect(formatSystemValue(3)).toBe('3');
    expect(formatSystemValue(true)).toBe('true');
  });
});
