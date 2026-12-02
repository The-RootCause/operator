import type { RuntimeApiKeySummary } from '@/types/platform';

/** Max length the create form accepts for a key name (the column is unbounded `text`; this is UX only). */
export const RUNTIME_KEY_NAME_MAX = 80;

/** Active keys first, then revoked; newest first within each group. Does not mutate the input. */
export function sortRuntimeApiKeys(keys: readonly RuntimeApiKeySummary[]): RuntimeApiKeySummary[] {
  return keys.toSorted((a, b) => {
    const revoked = Number(a.revokedAt !== null) - Number(b.revokedAt !== null);
    if (revoked !== 0) return revoked;
    return Date.parse(b.createdAt) - Date.parse(a.createdAt);
  });
}

/**
 * Usage line for a key: "Last used 3 minutes ago" / "Never used". `formatRelative` is injected so
 * the label stays testable without a clock (the view passes `formatRelativeTime`).
 */
export function lastUsedLabel(lastUsedAt: string | null, formatRelative: (iso: string) => string): string {
  return lastUsedAt ? `Last used ${formatRelative(lastUsedAt)}` : 'Never used';
}

/** Display form of a stored prefix: `rtk_live_abc` → `rtk_live_abc••••••••`. */
export function maskRuntimeKey(keyPrefix: string): string {
  return `${keyPrefix}••••••••`;
}

/** Validation for the create dialog; `undefined` when valid. */
export function validateRuntimeKeyName(name: string, existing: readonly RuntimeApiKeySummary[] = []): string | undefined {
  const trimmed = name.trim();
  if (!trimmed) return 'Enter a name.';
  if (trimmed.length > RUNTIME_KEY_NAME_MAX) return `Keep it under ${RUNTIME_KEY_NAME_MAX} characters.`;
  const clash = existing.some((k) => k.revokedAt === null && k.name.trim().toLowerCase() === trimmed.toLowerCase());
  if (clash) return 'An active key already has this name.';
  return undefined;
}
