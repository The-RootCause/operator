/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import {
  buildToolParamBindings,
  coerceResponseMappingFallback,
  paramRowsToSchema,
  parseQueryPairs,
  readSchemaPropertyNames,
  safeJson,
  schemaToParamRows
} from './tool-editor-utils';

describe('tool-editor-utils', () => {
  test('param rows <-> JSON Schema round-trip, skipping blank names', () => {
    const schema = paramRowsToSchema([
      { name: 'orderId', type: 'string', description: 'the id', required: true },
      { name: ' ', type: 'number', description: '', required: false },
      { name: 'limit', type: 'number', description: '', required: false }
    ]);
    expect(schema).toEqual({
      type: 'object',
      properties: { orderId: { type: 'string', description: 'the id' }, limit: { type: 'number' } },
      required: ['orderId']
    });
    expect(schemaToParamRows(schema)).toEqual([
      { name: 'orderId', type: 'string', description: 'the id', required: true },
      { name: 'limit', type: 'number', description: '', required: false }
    ]);
    expect(schemaToParamRows({ properties: { n: { type: 'integer' } } })[0].type).toBe('number');
  });

  test('buildToolParamBindings drops AGENT and incomplete rows, coerces fallbacks', () => {
    const params = [
      { name: 'a', type: 'number' as const, description: '', required: false },
      { name: 'b', type: 'string' as const, description: '', required: false },
      { name: 'c', type: 'string' as const, description: '', required: false }
    ];
    const blank = { stateKey: '', fallback: '', varKey: '', systemKey: '' };
    expect(
      buildToolParamBindings(
        {
          a: { ...blank, source: 'STATE', stateKey: 'count', fallback: '3' },
          b: { ...blank, source: 'AGENT' },
          c: { ...blank, source: 'SECRET' }
        },
        params
      )
    ).toEqual({ a: { source: 'STATE', stateKey: 'count', fallback: 3 } });
    expect(buildToolParamBindings({}, params)).toBeUndefined();
  });

  test('small parsers', () => {
    expect(coerceResponseMappingFallback('')).toBeUndefined();
    expect(coerceResponseMappingFallback('null')).toBeNull();
    expect(coerceResponseMappingFallback('42')).toBe(42);
    expect(coerceResponseMappingFallback('x')).toBe('x');
    expect(parseQueryPairs('https://x/y?a=1&b&c={{input.c}}')).toEqual([
      ['a', '1'],
      ['b', ''],
      ['c', '{{input.c}}']
    ]);
    expect(parseQueryPairs('https://x/y')).toEqual([]);
    expect(readSchemaPropertyNames('{"properties":{"x":{}}}')).toEqual(['x']);
    expect(readSchemaPropertyNames('{oops')).toEqual([]);
    expect(safeJson('{oops')).toBe('{}');
  });
});
