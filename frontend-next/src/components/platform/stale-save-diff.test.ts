/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { diffStaleSave, type StaleSaveField } from './stale-save-diff';

const fields: StaleSaveField[] = [
  { key: 'description', label: 'Description' },
  { key: 'jsonSchema', label: 'Schema' },
  { key: 'triggerGuidance', label: 'When to use' }
];

describe('diffStaleSave', () => {
  test('lists only fields where the saved version and the blocked edit differ, tagged by who changed them', () => {
    const base = { description: 'a', jsonSchema: { type: 'object' }, triggerGuidance: null };
    const current = { description: 'theirs', jsonSchema: { type: 'object' }, triggerGuidance: null };
    const mine = { description: 'a', jsonSchema: { type: 'object', required: ['x'] }, triggerGuidance: null };
    const rows = diffStaleSave(fields, base, current, mine);
    expect(rows.map((r) => [r.field.key, r.who])).toEqual([
      ['description', 'theirs'],
      ['jsonSchema', 'mine']
    ]);
    expect(rows[0].current).toBe('theirs');
    expect(rows[1].mine).toContain('"required"');
  });

  test('a field both sides changed differently is "both"', () => {
    const rows = diffStaleSave(fields, { description: 'a' }, { description: 'b' }, { description: 'c' });
    expect(rows).toHaveLength(1);
    expect(rows[0].who).toBe('both');
  });

  test('key order and null / undefined / empty string are not differences', () => {
    const base = { jsonSchema: { a: 1, b: 2 }, triggerGuidance: '' };
    const current = { jsonSchema: { b: 2, a: 1 }, triggerGuidance: null };
    const mine = { jsonSchema: { a: 1, b: 2 } };
    expect(diffStaleSave(fields, base, current, mine)).toEqual([]);
  });

  test('uses a field formatter for display only', () => {
    const rows = diffStaleSave(
      [{ key: 'modelConfigId', label: 'Model', format: (v) => (v === 'm1' ? 'Model one' : String(v)) }],
      { modelConfigId: 'm1' },
      { modelConfigId: 'm1' },
      { modelConfigId: 'm2' }
    );
    expect(rows[0].current).toBe('Model one');
    expect(rows[0].mine).toBe('m2');
  });
});
