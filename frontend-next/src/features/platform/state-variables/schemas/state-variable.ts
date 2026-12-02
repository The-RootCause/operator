import { z } from 'zod';

export const STATE_VARIABLE_TYPES = ['STRING', 'NUMBER', 'BOOLEAN', 'OBJECT', 'ARRAY'] as const;
export type StateVariableType = (typeof STATE_VARIABLE_TYPES)[number];

/**
 * `defaultValueText` is a free-text field holding a JSON literal (e.g. `"hello"`, `42`, `true`,
 * `{"a":1}`) — parsed to a real JSON value at submit time (`parseDefaultValue` below), mirroring
 * how `implementationBinding`/`jsonSchemaText` elsewhere in this app hand-author JSON in a textarea
 * rather than building a per-type form control. Empty string means "no default" (sent as
 * `undefined`, not JSON `null`, so the backend column stays `NULL` rather than storing a literal
 * JSON null default).
 *
 * `key` mirrors `environment-variables/schemas/environment-variable.ts`'s identifier rule and is
 * only editable on create — same "identify it going forward" rationale as that sibling namespace.
 */
export const stateVariableFormSchema = z.object({
  key: z
    .string()
    .min(1, 'Key is required')
    .regex(/^[A-Za-z_][A-Za-z0-9_]*$/, 'Use letters, numbers, and underscores only, starting with a letter or underscore'),
  type: z.enum(STATE_VARIABLE_TYPES),
  description: z.string(),
  defaultValueText: z.string().superRefine((value, ctx) => {
    if (value.trim() === '') return;
    try {
      JSON.parse(value);
    } catch {
      ctx.addIssue({ code: 'custom', message: 'Must be valid JSON (e.g. "hello", 42, true, {"a":1})' });
    }
  })
});

export type StateVariableFormValues = z.infer<typeof stateVariableFormSchema>;

/** `undefined` (no default) for a blank field, else the parsed JSON value. Assumes the value has
 * already passed `stateVariableFormSchema`'s validation. */
export function parseDefaultValue(defaultValueText: string): unknown {
  const trimmed = defaultValueText.trim();
  return trimmed === '' ? undefined : JSON.parse(trimmed);
}

/** Inverse of `parseDefaultValue`, for populating the edit drawer from a stored value. */
export function stringifyDefaultValue(defaultValue: unknown): string {
  return defaultValue === null || defaultValue === undefined ? '' : JSON.stringify(defaultValue);
}
