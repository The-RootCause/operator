/**
 * Pure comparison logic behind `StaleSaveDialog` (kept separate so it's unit-testable without antd).
 */

/** One comparable field of the entity: `key` reads the same property off base / current / mine. */
export interface StaleSaveField {
  key: string;
  label: string;
  /** Display text for a value (default: strings as-is, everything else pretty JSON). */
  format?: (value: unknown) => string;
}

export interface StaleSaveConflict {
  currentHeadSha: string;
  yourBaseSha: string;
}

export type StaleSaveSnapshot = Record<string, unknown>;

function defaultFormat(value: unknown): string {
  if (value === undefined || value === null || value === '') return '';
  if (typeof value === 'string') return value;
  return JSON.stringify(value, null, 2);
}

/** Key-order-insensitive equality, with null / undefined / '' treated as the same "unset". */
function canonical(value: unknown): string {
  if (value === undefined || value === null || value === '') return '';
  return JSON.stringify(value, (_k, v: unknown) =>
    v && typeof v === 'object' && !Array.isArray(v)
      ? Object.fromEntries(Object.entries(v as Record<string, unknown>).toSorted(([a], [b]) => a.localeCompare(b)))
      : v
  );
}

/** Who changed a field, relative to the version the editor loaded. */
export type Who = 'theirs' | 'mine' | 'both';

export interface StaleSaveRow {
  field: StaleSaveField;
  who: Who;
  current: string;
  mine: string;
}

/**
 * Field-level three-way comparison: `base` (what the editor loaded), `current` (what's saved now),
 * `mine` (what the blocked save tried to write). Only fields where the saved version and yours
 * differ are listed, each tagged with who changed it relative to the loaded base.
 */
export function diffStaleSave(
  fields: StaleSaveField[],
  base: StaleSaveSnapshot,
  current: StaleSaveSnapshot,
  mine: StaleSaveSnapshot
): StaleSaveRow[] {
  const rows: StaleSaveRow[] = [];
  for (const field of fields) {
    const b = canonical(base[field.key]);
    const c = canonical(current[field.key]);
    const m = canonical(mine[field.key]);
    if (c === m) continue;
    const theirsChanged = c !== b;
    const mineChanged = m !== b;
    const who: Who = theirsChanged && mineChanged ? 'both' : theirsChanged ? 'theirs' : 'mine';
    const format = field.format ?? defaultFormat;
    rows.push({ field, who, current: format(current[field.key]), mine: format(mine[field.key]) });
  }
  return rows;
}
