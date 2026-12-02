import type { StateVariableSummary } from '@/types/platform';

/**
 * Client-side mirror of the backend's initial-state rules (`ConversationStateService`): a JSON
 * object, identifier keys, declared keys typed, at most 100 keys / 64 KB. The backend stays the
 * authority — this only catches mistakes before a round-trip; a 400's message is shown as-is.
 */
export const MAX_STATE_KEYS = 100;
export const MAX_STATE_BYTES = 64 * 1024;
const KEY_PATTERN = /^[a-zA-Z_][a-zA-Z0-9_]*$/;

/** Prefill: every declared key with its default (or a typed placeholder when it has none). */
export function initialStateDraft(declarations: StateVariableSummary[]): string {
  const draft: Record<string, unknown> = {};
  for (const d of [...declarations].sort((a, b) => a.key.localeCompare(b.key))) {
    draft[d.key] = d.defaultValue ?? null;
  }
  return JSON.stringify(draft, null, 2);
}

export type InitialStateParse = { ok: true; state: Record<string, unknown> } | { ok: false; error: string };

function matchesType(type: string, value: unknown): boolean {
  switch (type) {
    case 'STRING':
      return typeof value === 'string';
    case 'NUMBER':
      return typeof value === 'number';
    case 'BOOLEAN':
      return typeof value === 'boolean';
    case 'OBJECT':
      return typeof value === 'object' && value !== null && !Array.isArray(value);
    case 'ARRAY':
      return Array.isArray(value);
    default:
      return true;
  }
}

/** Parses and validates the editor text. Blank text means "no initial state". */
export function parseInitialState(text: string, declarations: StateVariableSummary[]): InitialStateParse {
  if (!text.trim()) return { ok: true, state: {} };
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch (e) {
    return { ok: false, error: `Invalid JSON: ${e instanceof Error ? e.message : String(e)}` };
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
    return { ok: false, error: 'Initial state must be a JSON object of { key: value }.' };
  }
  const state = parsed as Record<string, unknown>;
  const keys = Object.keys(state);
  if (keys.length > MAX_STATE_KEYS) return { ok: false, error: `At most ${MAX_STATE_KEYS} keys are allowed.` };
  if (new TextEncoder().encode(JSON.stringify(state)).length > MAX_STATE_BYTES) {
    return { ok: false, error: `Initial state must be at most ${MAX_STATE_BYTES / 1024} KB.` };
  }
  const types = new Map(declarations.map((d) => [d.key, d.type]));
  for (const key of keys) {
    if (key.length > 128 || !KEY_PATTERN.test(key)) {
      return { ok: false, error: `Key "${key}" is invalid: use letters, digits and underscores, not starting with a digit.` };
    }
    const type = types.get(key);
    const value = state[key];
    if (type && value !== null && !matchesType(type, value)) {
      return { ok: false, error: `"${key}" is declared as ${type}.` };
    }
  }
  return { ok: true, state };
}

/**
 * Replay clock pin draft for the start request (`clockOverride` / `clockFrozen`, see
 * docs/system-variables.md). `override` is a `<input type="datetime-local">` value (local time, no
 * offset) or blank for "now".
 */
export interface ClockPinDraft {
  override: string;
  frozen: boolean;
}

export const EMPTY_CLOCK_PIN: ClockPinDraft = { override: '', frozen: false };

export type ClockPinParse =
  | { ok: true; request: { clockOverride?: string; clockFrozen?: boolean } }
  | { ok: false; error: string };

/** Converts the draft to start-request fields (ISO instant in UTC); blank + unfrozen = no pin. */
export function clockPinRequest(draft: ClockPinDraft): ClockPinParse {
  const request: { clockOverride?: string; clockFrozen?: boolean } = {};
  const text = draft.override.trim();
  if (text) {
    const date = new Date(text);
    if (Number.isNaN(date.getTime())) return { ok: false, error: 'Clock override is not a valid date and time.' };
    request.clockOverride = date.toISOString();
  }
  if (draft.frozen) request.clockFrozen = true;
  return { ok: true, request };
}

/** Whether a 400 `field` belongs to the start request's clock pin. */
export function isClockField(field: string): boolean {
  return field === 'clockOverride' || field === 'clockFrozen';
}
