import type { EnvironmentVariable } from '@/types/platform';

/** `variables.yaml` type hints (docs/environment-declarations.md); values are always text. */
export const VARIABLE_TYPES = ['string', 'number', 'boolean', 'json'] as const;
export type VariableType = (typeof VARIABLE_TYPES)[number];

export const VARIABLE_TYPE_OPTIONS = VARIABLE_TYPES.map((t) => ({ value: t, label: t }));

/** An environment variable with its declaration fields (type, description, pendingPrUrl). */
export type EnvVar = EnvironmentVariable;

/** The variable's declared type, `string` when absent or unknown. */
export function variableType(v: Pick<EnvVar, 'type'> | undefined): VariableType {
  const t = v?.type?.toLowerCase() ?? '';
  return (VARIABLE_TYPES as readonly string[]).includes(t) ? (t as VariableType) : 'string';
}
