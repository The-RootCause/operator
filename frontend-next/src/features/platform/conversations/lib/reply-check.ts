// Presentation helpers for `reply_check` timeline events (the agent's `runtime.guardrails` checks on
// a turn's final reply). Pure; shared by the transcript, trace, X-Ray and events views.

import type { ReplyCheckTimelineEvent } from '@/types/platform';
import type { StatusPillTone } from './turns';

export const REPLY_CHECK_OUTCOME_LABEL: Record<ReplyCheckTimelineEvent['outcome'], string> = {
  passed: 'passed',
  corrected: 'corrected',
  kept_draft: 'kept draft',
  observed: 'observed',
  error: 'check error'
};

/** `corrected` / `kept draft` / … — falls back to the raw value for an outcome added later. */
export function replyCheckOutcomeLabel(outcome: string): string {
  return (
    REPLY_CHECK_OUTCOME_LABEL[outcome as ReplyCheckTimelineEvent['outcome']] ??
    outcome.replaceAll('_', ' ')
  );
}

/** "Reply check · corrected · 1 re-prompt" (re-prompt count only when one was made). */
export function replyCheckSummary(event: ReplyCheckTimelineEvent): string {
  const parts = ['Reply check', replyCheckOutcomeLabel(event.outcome)];
  const attempts = event.attempts ?? 0;
  if (attempts > 0) parts.push(`${attempts} re-prompt${attempts === 1 ? '' : 's'}`);
  else if (event.outcome === 'observed' && (event.violations?.length ?? 0) > 0) {
    const n = event.violations.length;
    parts.push(`${n} violation${n === 1 ? '' : 's'}`);
  }
  return parts.join(' · ');
}

/**
 * Tone: passed → success; corrected → primary; kept draft / observed with violations → warning;
 * a check that errored failed open (the reply went out) → warning as well, never danger.
 */
export function replyCheckTone(event: ReplyCheckTimelineEvent): StatusPillTone {
  switch (event.outcome) {
    case 'passed':
      return 'success';
    case 'corrected':
      return 'primary';
    case 'observed':
      return (event.violations?.length ?? 0) > 0 ? 'warning' : 'success';
    default:
      return 'warning';
  }
}

/** Text-color class for the tone (icon tint). */
export function replyCheckTextClass(event: ReplyCheckTimelineEvent): string {
  const tone = replyCheckTone(event);
  return tone === 'success' ? 'text-success' : tone === 'primary' ? 'text-primary' : 'text-warning';
}
