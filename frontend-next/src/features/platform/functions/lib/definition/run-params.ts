// Run params for the test panel / manual run.
import type { FunctionParamSpec } from '@/types/platform';
import { str } from './internal';
import { coerceParamDefault } from './values';

/** Initial raw text per param: its default, else blank. */
export function initialParamValues(
  params: Record<string, FunctionParamSpec> | undefined
): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [name, spec] of Object.entries(params ?? {})) {
    out[name] =
      spec.default === undefined
        ? ''
        : spec.type === 'string'
          ? str(spec.default)
          : JSON.stringify(spec.default);
  }
  return out;
}

/** Raw form text → typed params (blank = omitted so the server applies the default). */
export function buildRunParams(
  params: Record<string, FunctionParamSpec> | undefined,
  raw: Record<string, string>
): { values: Record<string, unknown>; errors: Record<string, string> } {
  const values: Record<string, unknown> = {};
  const errors: Record<string, string> = {};
  for (const [name, spec] of Object.entries(params ?? {})) {
    const text = raw[name] ?? '';
    if (!text.trim()) {
      if (spec.required && spec.default === undefined) errors[name] = 'Required';
      continue;
    }
    const v = coerceParamDefault(spec.type, text);
    const ok =
      spec.type === 'string' ||
      ((spec.type === 'number' || spec.type === 'integer') &&
        typeof v === 'number' &&
        (spec.type === 'number' || Number.isInteger(v))) ||
      (spec.type === 'boolean' && typeof v === 'boolean') ||
      (spec.type === 'object' && !!v && typeof v === 'object' && !Array.isArray(v)) ||
      (spec.type === 'array' && Array.isArray(v));
    if (!ok) errors[name] = `Not a valid ${spec.type}`;
    else values[name] = v;
  }
  return { values, errors };
}
