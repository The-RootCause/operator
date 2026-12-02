'use client';

import type { ReindexResult } from '@/types/platform';
import { useMutationState } from '@tanstack/react-query';
import { kbReindexingMutationKey } from './mutations';

/**
 * Backend reindex errors embed the provider's raw JSON error body (multi-line). Condense to
 * "<prefix>: <first sentence of the provider's message>" so it fits a banner line.
 */
export function summarizeReindexError(raw: string | null | undefined): string | null {
  if (!raw) return null;
  const brace = raw.indexOf('{');
  const prefix = (brace >= 0 ? raw.slice(0, brace) : raw.split('\n')[0]).trim().replace(/:$/, '');
  const inner = /"message"\s*:\s*"([^"]+)"/.exec(raw)?.[1];
  const sentence = inner ? (inner.split(/(?<=\.)\s/)[0] ?? inner) : null;
  const text = sentence ? (prefix ? `${prefix}: ${sentence}` : sentence) : prefix;
  return text.length > 180 ? `${text.slice(0, 177)}…` : text;
}

export type ReindexOutcome = { failed: boolean; message: string | null; at: number };

function isReindexResult(data: unknown): data is ReindexResult {
  return typeof data === 'object' && data !== null && 'sourcesProcessed' in data;
}

/**
 * The most recent finished manual re-index of this knowledge base in THIS browser session, read
 * from the TanStack mutation cache (`kbReindexingMutationKey`). The backend persists no per-KB
 * "last error"/health field, so this is the only honest source for the design's "indexing failed"
 * states — it resets on reload. Settings saves share the key but resolve to a change-proposal body,
 * so only `ReindexResult`-shaped successes and outright request errors count.
 */
export function useLastReindexOutcome(envId: string, kbId: string): ReindexOutcome | null {
  const outcomes = useMutationState({
    filters: { mutationKey: kbReindexingMutationKey(envId, kbId) },
    select: (m): ReindexOutcome | null => {
      const { status, data, error, submittedAt } = m.state;
      if (status === 'error') {
        return { failed: true, message: summarizeReindexError(error instanceof Error ? error.message : null), at: submittedAt };
      }
      if (status === 'success' && isReindexResult(data)) {
        const failed = data.status === 'skipped' || data.sourcesFailed > 0 || data.errors.length > 0;
        return { failed, message: summarizeReindexError(data.errors[0]), at: submittedAt };
      }
      return null;
    }
  });
  return outcomes.filter((o): o is ReindexOutcome => o !== null).at(-1) ?? null;
}
