/**
 * Reranker wizard state (Credentials → Ranking → Test → Attach). One object, owned by
 * `RerankerWizard`, survives step navigation. Anything the draft test covers (credentials, model,
 * numbers) invalidates a passed test when it changes: `test` is cleared and the stepper can't go
 * past the Test step until it's re-run.
 */

import {
  credentialBody,
  type CredentialState
} from '@/components/platform/connection-wizard/credentials';
import type { RerankerPayload, RerankerTestResult, VerifyCredentialsResult } from '../../types';

export const STEP_CREDENTIALS = 0;
export const STEP_RANKING = 1;
export const STEP_TEST = 2;
export const STEP_ATTACH = 3;

export const DEFAULT_QUESTION = 'Can I return headphones I\'ve already opened?';

export interface RerankerWizardState {
  current: number;
  furthest: number;
  cred: CredentialState;
  /** Last verify result; `verified` = the current credentials passed it (manage mode: true until changed). */
  verify: VerifyCredentialsResult | null;
  verified: boolean;
  /** The provider explicitly rejected the key (verify returned ok=false): blocks Continue. */
  keyRejected: boolean;
  /** Manage mode: the stored key hint (`••••41bd`), shown until the key changes. */
  storedKeyHint: string | null;
  model: string | null;
  /** Kept as strings while editing; parsed by `rankingNumbers`. */
  candidates: string;
  keepTop: string;
  minScore: number;
  question: string;
  knowledgeBaseId: string | null;
  test: RerankerTestResult | null;
  testError: string | null;
  /** Shown on the Test step (409 `test_required`, or "run it before saving"). */
  testNotice: string | null;
  /** null = every knowledge base (the default). */
  attach: string[] | null;
  saveError: string | null;
  dirty: boolean;
}

export function initialState(cred: CredentialState): RerankerWizardState {
  return {
    current: STEP_CREDENTIALS,
    furthest: STEP_CREDENTIALS,
    cred,
    verify: null,
    verified: false,
    keyRejected: false,
    storedKeyHint: null,
    model: null,
    candidates: '50',
    keepTop: '5',
    minScore: 0.3,
    question: DEFAULT_QUESTION,
    knowledgeBaseId: null,
    test: null,
    testError: null,
    testNotice: null,
    attach: null,
    saveError: null,
    dirty: false
  };
}

/** Clears a passed test and pulls `furthest` back so Attach needs a fresh run. */
export function invalidateTest(s: RerankerWizardState): Partial<RerankerWizardState> {
  return { test: null, testError: null, furthest: Math.min(s.furthest, Math.max(s.current, STEP_TEST)) };
}

export function rankingNumbers(s: Pick<RerankerWizardState, 'candidates' | 'keepTop'>) {
  const candidates = Number.parseInt(s.candidates, 10);
  const keepTop = Number.parseInt(s.keepTop, 10);
  const candidatesError =
    !Number.isFinite(candidates) || candidates < 1 ? 'Enter at least 1.' : candidates > 1000 ? 'At most 1000.' : null;
  const keepTopError =
    !Number.isFinite(keepTop) || keepTop < 1
      ? 'Enter at least 1.'
      : Number.isFinite(candidates) && keepTop > candidates
        ? 'Can’t keep more than you score.'
        : null;
  return { candidates, keepTop, candidatesError, keepTopError, valid: !candidatesError && !keepTopError };
}

/** Provider field values other than `baseUrl` → `extra` (the service sends them as the backend's `config`). */
export function extraFields(fields: Record<string, string>) {
  const extra = Object.fromEntries(Object.entries(fields).filter(([k, v]) => k !== 'baseUrl' && v.trim() !== ''));
  return Object.keys(extra).length ? { extra } : {};
}

export function buildPayload(
  s: RerankerWizardState,
  provider: string,
  name: string,
  /** Send the credential part (false: no key needed, or an optional key left empty). */
  withKey: boolean,
  allKbIds: string[]
): RerankerPayload {
  const n = rankingNumbers(s);
  const cred = withKey ? credentialBody(s.cred) : { credentialRef: null };
  return {
    provider,
    name,
    ...cred,
    credentialRef: cred.credentialRef ?? null,
    baseUrl: s.cred.fields.baseUrl?.trim() || null,
    ...extraFields(s.cred.fields),
    model: s.model ?? '',
    candidates: n.candidates,
    keepTop: n.keepTop,
    minScore: Math.round(s.minScore * 100) / 100,
    attachKnowledgeBaseIds: s.attach ?? allKbIds,
    testRunId: s.test?.passed ? s.test.testRunId : null
  };
}

export function errorMessage(e: unknown, fallback: string) {
  if (e && typeof e === 'object' && 'message' in e && typeof (e as { message: unknown }).message === 'string')
    return (e as { message: string }).message || fallback;
  return fallback;
}
