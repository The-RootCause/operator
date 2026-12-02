// Helpers shared by the definition modules; not part of the public `definition` API (index.ts).
import { uid, type KvRow } from './form';
import { textToValue, valueToText } from './values';

export function mapToRows(map: unknown): KvRow[] {
  if (!map || typeof map !== 'object' || Array.isArray(map)) return [];
  return Object.entries(map as Record<string, unknown>).map(([key, value]) => ({
    uid: uid('k'),
    key,
    value: valueToText(value)
  }));
}

export function rowsToMap(rows: KvRow[]): Record<string, unknown> | undefined {
  const out: Record<string, unknown> = {};
  for (const r of rows) if (r.key.trim()) out[r.key.trim()] = textToValue(r.value);
  return Object.keys(out).length ? out : undefined;
}

/** Free-JSON field (webhook body / end output) → text: objects pretty-printed. */
export function jsonFieldToText(value: unknown): string {
  if (value === undefined || value === null) return '';
  if (typeof value === 'string') return value;
  return JSON.stringify(value, null, 2);
}

/** Parse a JSON text, `undefined` when blank, `null` marker object when invalid. */
export function parseJsonText(text: string): { ok: true; value: unknown } | { ok: false } {
  if (!text.trim()) return { ok: true, value: undefined };
  try {
    return { ok: true, value: JSON.parse(text) };
  } catch {
    return { ok: false };
  }
}

export const str = (v: unknown) => (typeof v === 'string' ? v : v == null ? '' : String(v));
export const num = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : null);
