/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { buildHeadersPatch, type HeaderRow } from './headers-patch';

const existingRow = (name: string, action: HeaderRow['action'] = 'keep', value = ''): HeaderRow => ({
  key: name,
  name,
  value,
  existing: true,
  action
});
const newRow = (name: string, value: string): HeaderRow => ({ key: `new-${name}`, name, value, existing: false, action: 'keep' });

describe('buildHeadersPatch', () => {
  test('untouched existing headers → undefined (keep all)', () => {
    expect(buildHeadersPatch(['Authorization', 'x-bt-parent'], [existingRow('Authorization'), existingRow('x-bt-parent')])).toBeUndefined();
  });

  test('no rows on create → undefined', () => {
    expect(buildHeadersPatch([], [])).toBeUndefined();
  });

  test('replace with a value sets it; replace left blank keeps it', () => {
    expect(
      buildHeadersPatch(['Authorization', 'x-bt-parent'], [existingRow('Authorization', 'replace', 'Bearer new'), existingRow('x-bt-parent', 'replace')])
    ).toEqual({ Authorization: 'Bearer new' });
  });

  test('remove sends an empty value', () => {
    expect(buildHeadersPatch(['Authorization'], [existingRow('Authorization', 'remove', 'ignored')])).toEqual({ Authorization: '' });
  });

  test('new rows need both a name and a value; names are trimmed', () => {
    expect(buildHeadersPatch([], [newRow('  api_key ', 'secret'), newRow('', 'orphan'), newRow('space_id', '')])).toEqual({
      api_key: 'secret'
    });
  });

  test('existing names missing from rows are not mentioned (kept)', () => {
    expect(buildHeadersPatch(['Authorization', 'x-other'], [existingRow('Authorization', 'remove')])).toEqual({ Authorization: '' });
  });

  test('a new row reusing an existing name replaces it', () => {
    expect(buildHeadersPatch(['Authorization'], [newRow('Authorization', 'Bearer x')])).toEqual({ Authorization: 'Bearer x' });
  });
});
