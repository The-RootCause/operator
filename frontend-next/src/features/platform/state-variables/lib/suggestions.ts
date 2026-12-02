/**
 * Pure helpers for the "Detected from initializations" card (`components/state-suggestions-card.tsx`)
 * — no React, no fetching, unit-tested in `suggestions.test.ts`.
 */
import type { ShapeNode, StateShapeSuggestion } from '@/types/platform';
import { STATE_VARIABLE_TYPES, type StateVariableType } from '../schemas/state-variable';

export interface ShapePreviewRow {
  /** `address.city`, `items[]`, `items[].sku`, … — always prefixed with the state key. */
  path: string;
  type: string;
  /** Nesting depth below the key (1 = direct child). */
  depth: number;
  /** Share of the parent's samples that carried this path (0..100), or `null` for an array's
   *  `[]` element row, whose `seen` counts sampled elements rather than parent occurrences. */
  presencePct: number | null;
  seen: number;
}

/**
 * Flattens an observed `ShapeNode` into preview rows, depth-first, properties sorted by key. The
 * root node itself is not a row (it's the suggestion's own header). Object children's presence is
 * `child.seen / parent.seen`; an array contributes a `key[]` row for its elements, and the element
 * object's properties are relative to the sampled elements.
 */
export function flattenShape(key: string, shape: ShapeNode | null | undefined): ShapePreviewRow[] {
  const rows: ShapePreviewRow[] = [];
  if (!shape) return rows;
  const walk = (node: ShapeNode, path: string, depth: number) => {
    if (node.properties) {
      for (const name of Object.keys(node.properties).toSorted()) {
        const child = node.properties[name];
        const childPath = `${path}.${name}`;
        rows.push({
          path: childPath,
          type: child.type,
          depth: depth + 1,
          presencePct: ratioPct(child.seen, node.seen),
          seen: child.seen
        });
        walk(child, childPath, depth + 1);
      }
    }
    if (node.items) {
      const itemPath = `${path}[]`;
      rows.push({ path: itemPath, type: node.items.type, depth: depth + 1, presencePct: null, seen: node.items.seen });
      walk(node.items, itemPath, depth + 1);
    }
  };
  walk(shape, key, 0);
  return rows;
}

function ratioPct(part: number, whole: number): number {
  if (!whole || whole <= 0) return 0;
  return Math.max(0, Math.min(100, (part / whole) * 100));
}

/** `0.873` → `"87%"`; never rounds a non-zero share to `0%` or a partial one to `100%`. */
export function formatPresence(ratio: number): string {
  return formatPct(ratio * 100);
}

/** Same as `formatPresence`, for a value already in 0..100. */
export function formatPct(pct: number): string {
  if (!Number.isFinite(pct) || pct <= 0) return '0%';
  if (pct >= 100) return '100%';
  const rounded = Math.round(pct);
  if (rounded === 0) return '<1%';
  if (rounded === 100) return '>99%';
  return `${rounded}%`;
}

/** Splits the endpoint's list: undeclared suggestions (most-seen first) vs declared-type mismatch
 *  warnings (by key). */
export function splitSuggestions(list: readonly StateShapeSuggestion[]): {
  suggestions: StateShapeSuggestion[];
  mismatches: StateShapeSuggestion[];
} {
  const suggestions = list
    .filter((s) => !s.declared)
    .toSorted((a, b) => b.occurrences - a.occurrences || a.key.localeCompare(b.key));
  const mismatches = list.filter((s) => s.declared && s.declaredTypeMismatch).toSorted((a, b) => a.key.localeCompare(b.key));
  return { suggestions, mismatches };
}

/** Declare needs the admin to pick a type when the backend couldn't settle on one. */
export function needsTypeChoice(s: Pick<StateShapeSuggestion, 'suggestedType'>): boolean {
  return s.suggestedType == null;
}

const JSON_TO_DECLARED: Record<string, StateVariableType> = {
  string: 'STRING',
  integer: 'NUMBER',
  number: 'NUMBER',
  boolean: 'BOOLEAN',
  object: 'OBJECT',
  array: 'ARRAY'
};

/** The declarable types, ordered with the ones the inferred union points at first (`null` and
 *  unknown members ignored) — the options for the "Declare as…" picker. */
export function typeChoices(inferredType: string): StateVariableType[] {
  const preferred: StateVariableType[] = [];
  for (const part of inferredType.split('|')) {
    const t = JSON_TO_DECLARED[part.trim().toLowerCase()];
    if (t && !preferred.includes(t)) preferred.push(t);
  }
  return [...preferred, ...STATE_VARIABLE_TYPES.filter((t) => !preferred.includes(t))];
}

/** `integer|null` → `integer | null` for display. */
export function formatInferredType(inferredType: string): string {
  return inferredType
    .split('|')
    .map((p) => p.trim())
    .filter(Boolean)
    .join(' | ');
}

/** Compact one-line rendering of an example value, truncated with an ellipsis. */
export function formatExample(value: unknown, max = 60): string {
  let text: string;
  try {
    text = value === undefined ? 'undefined' : JSON.stringify(value);
  } catch {
    text = String(value);
  }
  if (text === undefined) text = String(value);
  return text.length > max ? `${text.slice(0, Math.max(0, max - 1))}…` : text;
}

const SOURCE_LABELS: Record<string, string> = {
  start: 'start endpoint',
  voiceflow: 'runtime interact',
  transcript: 'transcript API',
  patch: 'state PATCH'
};

export function formatSource(source: string): string {
  return SOURCE_LABELS[source] ?? source;
}

/** "`plan` is declared STRING but initializations sent integer" (as plain text parts). */
export function mismatchMessage(s: Pick<StateShapeSuggestion, 'key' | 'declaredType' | 'inferredType'>): string {
  const declared = s.declaredType ?? 'another type';
  return `${s.key} is declared ${declared} but initializations sent ${formatInferredType(s.inferredType)}`;
}

/** Object/array keys get a collapsible shape preview. */
export function hasShapePreview(s: Pick<StateShapeSuggestion, 'key' | 'shape'>): boolean {
  return flattenShape(s.key, s.shape).length > 0;
}
