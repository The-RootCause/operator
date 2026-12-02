/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { ShapeNode, StateShapeSuggestion } from '@/types/platform';
import {
  flattenShape,
  formatExample,
  formatInferredType,
  formatPct,
  formatPresence,
  hasShapePreview,
  mismatchMessage,
  needsTypeChoice,
  splitSuggestions,
  typeChoices
} from './suggestions';

const suggestion = (over: Partial<StateShapeSuggestion>): StateShapeSuggestion => ({
  key: 'k',
  inferredType: 'string',
  suggestedType: 'STRING',
  shape: null,
  occurrences: 1,
  presenceRatio: 1,
  firstSeen: '',
  lastSeen: '',
  sources: ['start'],
  examples: [],
  redacted: false,
  inconsistent: false,
  declared: false,
  declaredType: null,
  declaredTypeMismatch: false,
  ...over
});

describe('flattenShape', () => {
  test('nested objects become dotted paths with presence relative to the parent', () => {
    const shape: ShapeNode = {
      type: 'object',
      seen: 10,
      properties: {
        zip: { type: 'string', seen: 5 },
        city: {
          type: 'object',
          seen: 10,
          properties: { name: { type: 'string', seen: 4 } }
        }
      }
    };
    expect(flattenShape('address', shape)).toEqual([
      { path: 'address.city', type: 'object', depth: 1, presencePct: 100, seen: 10 },
      { path: 'address.city.name', type: 'string', depth: 2, presencePct: 40, seen: 4 },
      { path: 'address.zip', type: 'string', depth: 1, presencePct: 50, seen: 5 }
    ]);
  });

  test('arrays get a [] element row and element properties relative to sampled elements', () => {
    const shape: ShapeNode = {
      type: 'array',
      seen: 3,
      items: { type: 'object', seen: 8, properties: { sku: { type: 'string', seen: 8 }, qty: { type: 'integer', seen: 2 } } }
    };
    expect(flattenShape('items', shape)).toEqual([
      { path: 'items[]', type: 'object', depth: 1, presencePct: null, seen: 8 },
      { path: 'items[].qty', type: 'integer', depth: 2, presencePct: 25, seen: 2 },
      { path: 'items[].sku', type: 'string', depth: 2, presencePct: 100, seen: 8 }
    ]);
  });

  test('scalars, null shapes and a zero parent count are safe', () => {
    expect(flattenShape('x', null)).toEqual([]);
    expect(flattenShape('x', { type: 'string', seen: 3 })).toEqual([]);
    expect(flattenShape('x', { type: 'object', seen: 0, properties: { a: { type: 'string', seen: 0 } } })[0].presencePct).toBe(0);
  });

  test('hasShapePreview only for keys with nested structure', () => {
    expect(hasShapePreview({ key: 'a', shape: null })).toBe(false);
    expect(hasShapePreview({ key: 'a', shape: { type: 'object', seen: 1, properties: {} } })).toBe(false);
    expect(hasShapePreview({ key: 'a', shape: { type: 'array', seen: 1, items: { type: 'string', seen: 2 } } })).toBe(true);
  });
});

describe('percent formatting', () => {
  test('rounds, but never to a misleading 0% or 100%', () => {
    expect(formatPresence(0.873)).toBe('87%');
    expect(formatPresence(1)).toBe('100%');
    expect(formatPresence(0)).toBe('0%');
    expect(formatPresence(0.001)).toBe('<1%');
    expect(formatPresence(0.998)).toBe('>99%');
    expect(formatPct(Number.NaN)).toBe('0%');
    expect(formatPct(150)).toBe('100%');
  });
});

describe('splitSuggestions', () => {
  test('separates suggestions (most seen first) from declared mismatches', () => {
    const list = [
      suggestion({ key: 'b', occurrences: 2 }),
      suggestion({ key: 'plan', declared: true, declaredType: 'STRING', declaredTypeMismatch: true }),
      suggestion({ key: 'a', occurrences: 2 }),
      suggestion({ key: 'c', occurrences: 9 }),
      suggestion({ key: 'ok', declared: true, declaredType: 'STRING', declaredTypeMismatch: false })
    ];
    const { suggestions, mismatches } = splitSuggestions(list);
    expect(suggestions.map((s) => s.key)).toEqual(['c', 'a', 'b']);
    expect(mismatches.map((s) => s.key)).toEqual(['plan']);
  });
});

describe('type choice', () => {
  test('needsTypeChoice only when the backend has no suggestedType', () => {
    expect(needsTypeChoice({ suggestedType: null })).toBe(true);
    expect(needsTypeChoice({ suggestedType: 'NUMBER' })).toBe(false);
  });

  test('typeChoices puts the inferred union first, ignoring null', () => {
    expect(typeChoices('string|integer|null')).toEqual(['STRING', 'NUMBER', 'BOOLEAN', 'OBJECT', 'ARRAY']);
    expect(typeChoices('boolean|object')).toEqual(['BOOLEAN', 'OBJECT', 'STRING', 'NUMBER', 'ARRAY']);
    expect(typeChoices('integer|number')).toEqual(['NUMBER', 'STRING', 'BOOLEAN', 'OBJECT', 'ARRAY']);
    expect(typeChoices('null')).toEqual(['STRING', 'NUMBER', 'BOOLEAN', 'OBJECT', 'ARRAY']);
  });
});

describe('display helpers', () => {
  test('formatInferredType spaces a union', () => {
    expect(formatInferredType('string|null')).toBe('string | null');
    expect(formatInferredType('integer')).toBe('integer');
  });

  test('formatExample renders JSON and truncates', () => {
    expect(formatExample('pro')).toBe('"pro"');
    expect(formatExample({ a: 1 })).toBe('{"a":1}');
    expect(formatExample(null)).toBe('null');
    expect(formatExample('x'.repeat(100), 10)).toBe(`"${'x'.repeat(8)}…`);
    expect(formatExample('x'.repeat(100), 10)).toHaveLength(10);
  });

  test('mismatchMessage', () => {
    expect(mismatchMessage({ key: 'plan', declaredType: 'STRING', inferredType: 'integer' })).toBe(
      'plan is declared STRING but initializations sent integer'
    );
  });
});
