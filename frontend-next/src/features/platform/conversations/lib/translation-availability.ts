// Transcript translation availability (docs/transcript-translation.md, "UI"): a per-conversation
// circuit breaker. The first translate call that proves translation can't work for this project —
// 409 `NO_CHAT_MODEL`, or a 5xx / network failure (502 `TRANSLATION_FAILED` covers a model that
// errors or times out) — marks translation unavailable; every other bubble then stops requesting
// and shows its original text, and one notice explains why. Pure, so it's unit-tested
// (`translation-availability.test.ts`); `components/translated-text.tsx` wires it to React.

import { getHttpStatus } from '@/lib/platform-api/errors';

export type TranslationUnavailableKind = 'no-model' | 'failed';

export interface TranslationUnavailable {
  kind: TranslationUnavailableKind;
  /** The backend's message, when it sent one (shown as a tooltip / secondary line). */
  detail: string | null;
}

function errorField(error: unknown, field: 'errorCode' | 'message'): string | null {
  if (error && typeof error === 'object' && field in error) {
    const value = (error as Record<string, unknown>)[field];
    return typeof value === 'string' && value.trim() ? value : null;
  }
  return null;
}

/**
 * Whether a translate call's error trips the breaker. 409 `NO_CHAT_MODEL` → `no-model`; any 5xx
 * or a failure without an HTTP status (network down, aborted connection) → `failed`. Anything else
 * (400 bad id, 404 message gone, 403) is about that one message → `null`, the bubble handles it.
 */
export function classifyTranslationError(error: unknown): TranslationUnavailable | null {
  const status = getHttpStatus(error);
  const detail = errorField(error, 'message');
  if (status === 409 && errorField(error, 'errorCode') === 'NO_CHAT_MODEL')
    return { kind: 'no-model', detail };
  if (status === undefined || status >= 500) return { kind: 'failed', detail };
  return null;
}

/**
 * The pre-check when the switch turns on: `GET /projects/{id}/utility-model`'s
 * `effectiveModelConfigId` null means no usable chat model → `no-model` without any translate call.
 * `undefined` (not loaded, or the check itself failed) doesn't trip — the translate calls decide.
 */
export function availabilityFromUtilityModel(
  view: { effectiveModelConfigId: string | null } | null | undefined
): TranslationUnavailable | null {
  if (!view) return null;
  return view.effectiveModelConfigId ? null : { kind: 'no-model', detail: null };
}

/** The first reason wins — later failures of in-flight calls don't replace it. */
export function tripBreaker(
  current: TranslationUnavailable | null,
  next: TranslationUnavailable | null
): TranslationUnavailable | null {
  return current ?? next;
}

export type TranslationPhase = 'off' | 'checking' | 'available' | 'unavailable';

/**
 * Whether bubbles may request translations right now. `checking` = the switch is on but the utility
 * model pre-check hasn't answered yet; bubbles wait (showing the original, no spinner).
 */
export function translationPhase({
  enabled,
  utilityChecked,
  unavailable
}: {
  enabled: boolean;
  utilityChecked: boolean;
  unavailable: TranslationUnavailable | null;
}): TranslationPhase {
  if (!enabled) return 'off';
  if (unavailable) return 'unavailable';
  return utilityChecked ? 'available' : 'checking';
}

export interface TranslationNotice {
  title: string;
  body: string;
  /** Offer "Retry" (resets the breaker) — for transient failures, not for a missing model. */
  retryable: boolean;
}

/** The single notice shown above the transcript while translation is unavailable. */
export function translationNotice(state: TranslationUnavailable): TranslationNotice {
  if (state.kind === 'no-model') {
    return {
      title: 'Translation unavailable — configure a utility model',
      body: 'This project has no usable chat model for translation. Showing the original messages.',
      retryable: false
    };
  }
  return {
    title: 'Translation failed — the utility model could not be reached',
    body: 'Showing the original messages. Check the utility model and try again.',
    retryable: true
  };
}
