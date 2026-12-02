/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { RuntimeApiKeySummary } from '@/types/platform';
import { lastUsedLabel, maskRuntimeKey, RUNTIME_KEY_NAME_MAX, sortRuntimeApiKeys, validateRuntimeKeyName } from './keys';

function key(id: string, createdAt: string, revokedAt: string | null = null, name = id): RuntimeApiKeySummary {
  return { id, projectId: 'project-1', name, keyPrefix: 'rtk_live_xyz', createdAt, revokedAt, lastUsedAt: null };
}

describe('sortRuntimeApiKeys', () => {
  test('active keys come first, newest first within each group', () => {
    const keys = [
      key('old-active', '2026-01-01T00:00:00Z'),
      key('new-revoked', '2026-03-01T00:00:00Z', '2026-03-02T00:00:00Z'),
      key('new-active', '2026-02-01T00:00:00Z'),
      key('old-revoked', '2026-01-15T00:00:00Z', '2026-01-20T00:00:00Z')
    ];
    expect(sortRuntimeApiKeys(keys).map((k) => k.id)).toEqual(['new-active', 'old-active', 'new-revoked', 'old-revoked']);
  });

  test('does not mutate the input', () => {
    const keys = [key('a', '2026-01-01T00:00:00Z'), key('b', '2026-02-01T00:00:00Z')];
    sortRuntimeApiKeys(keys);
    expect(keys.map((k) => k.id)).toEqual(['a', 'b']);
  });
});

describe('lastUsedLabel', () => {
  test('never-used keys say so', () => {
    expect(lastUsedLabel(null, () => 'unused')).toBe('Never used');
  });

  test('used keys show the relative time', () => {
    expect(lastUsedLabel('2026-03-01T10:00:00Z', (iso) => `rel(${iso})`)).toBe('Last used rel(2026-03-01T10:00:00Z)');
  });
});

describe('maskRuntimeKey', () => {
  test('appends a fixed mask to the stored prefix', () => {
    expect(maskRuntimeKey('rtk_live_xyz')).toBe('rtk_live_xyz••••••••');
  });
});

describe('validateRuntimeKeyName', () => {
  test('requires a non-blank name', () => {
    expect(validateRuntimeKeyName('   ')).toBe('Enter a name.');
  });

  test('caps the length', () => {
    expect(validateRuntimeKeyName('x'.repeat(RUNTIME_KEY_NAME_MAX + 1))).toBeDefined();
    expect(validateRuntimeKeyName('x'.repeat(RUNTIME_KEY_NAME_MAX))).toBeUndefined();
  });

  test('rejects a case-insensitive clash with an active key only', () => {
    const existing = [
      key('a', '2026-01-01T00:00:00Z', null, 'Website widget'),
      key('b', '2026-01-01T00:00:00Z', '2026-01-02T00:00:00Z', 'Old backend')
    ];
    expect(validateRuntimeKeyName(' website WIDGET ', existing)).toBe('An active key already has this name.');
    expect(validateRuntimeKeyName('Old backend', existing)).toBeUndefined();
  });
});
