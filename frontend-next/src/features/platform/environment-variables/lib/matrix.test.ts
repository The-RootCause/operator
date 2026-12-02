import { describe, expect, test } from 'bun:test';
import { buildRows, filterRows } from './matrix';
import { variableType, type EnvVar } from './variable-schema';

const v = (key: string, extra: Partial<EnvVar> = {}): EnvVar => ({
  id: `id-${key}`,
  environmentId: 'env-a',
  key,
  value: 'x',
  isSecret: false,
  ...extra
});

describe('variable matrix', () => {
  const rows = buildRows(
    'env-a',
    new Map([
      [
        'env-a',
        [
          v('API_URL', { description: 'Base URL of the orders API' }),
          v('RETRIES', { type: 'number' })
        ]
      ],
      ['env-b', [v('API_TOKEN', { isSecret: true, value: null, needsValue: true })]]
    ]),
    () => []
  );

  test('rows keep the current environment first, then keys set elsewhere', () => {
    expect(rows.map((r) => r.key)).toEqual(['API_URL', 'RETRIES', 'API_TOKEN']);
    expect(rows[2].current).toBeUndefined();
  });

  test('type filter uses the declared type, secret filter the flag', () => {
    expect(filterRows(rows, '', 'number').map((r) => r.key)).toEqual(['RETRIES']);
    expect(filterRows(rows, '', 'string').map((r) => r.key)).toEqual(['API_URL', 'API_TOKEN']);
    expect(filterRows(rows, '', 'secret').map((r) => r.key)).toEqual(['API_TOKEN']);
  });

  test('search matches descriptions', () => {
    expect(filterRows(rows, 'orders', 'all').map((r) => r.key)).toEqual(['API_URL']);
  });

  test('unknown or missing types read as string', () => {
    expect(variableType({ type: 'JSON' })).toBe('json');
    expect(variableType({ type: 'blob' })).toBe('string');
    expect(variableType(undefined)).toBe('string');
  });
});
