// Literal <-> text helpers for templated values and typed param defaults.
import type { FunctionParamType } from '@/types/platform';

/** Text for a templated value: strings verbatim, anything else as JSON. */
export function valueToText(value: unknown): string {
  if (value === undefined) return '';
  if (typeof value === 'string') return value;
  return JSON.stringify(value);
}

/**
 * Inverse of `valueToText`: a JSON literal that isn't a string (`true`, `42`, `null`, `{…}`, `[…]`)
 * keeps its type; everything else (incl. `{{ templates }}`) stays a string.
 */
export function textToValue(text: string): unknown {
  const t = text.trim();
  if (t === '') return '';
  if (
    /^(true|false|null|-?\d+(\.\d+)?([eE][+-]?\d+)?)$/.test(t) ||
    ((t.startsWith('{') || t.startsWith('[')) && !t.startsWith('{{'))
  ) {
    try {
      return JSON.parse(t);
    } catch {
      return text;
    }
  }
  return text;
}

export function coerceParamDefault(type: FunctionParamType, text: string): unknown {
  const t = text.trim();
  if (t === '') return undefined;
  switch (type) {
    case 'string':
      return text;
    case 'number':
    case 'integer': {
      const n = Number(t);
      return Number.isFinite(n) ? n : text;
    }
    case 'boolean':
      return t === 'true' ? true : t === 'false' ? false : text;
    default:
      try {
        return JSON.parse(t);
      } catch {
        return text;
      }
  }
}
