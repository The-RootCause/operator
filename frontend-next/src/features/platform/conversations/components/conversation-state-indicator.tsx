'use client';

// Status pill for the Conversations list: the local `StatePill` toned by the
// conversation's turn-state, with the rippling dot kept for live (in-flight) states. Driven by
// `currentState ?? status` — see `../lib/conversation-state.ts`'s header comment for the
// fallback-to-legacy-`status` behavior and the provisional-enum-values caveat.

import { Icons } from '@/components/icons';
import type { StatusTone } from '@/components/platform/status-colors';
import type { StatusPillTone } from '../lib/turns';
import { StatePill } from './conversation-ui';
import { conversationStateKind, conversationStateTone } from '../lib/conversation-state';

const TONE: Record<StatusTone, StatusPillTone> = {
  primary: 'primary',
  attention: 'warning',
  bad: 'danger',
  good: 'success',
  neutral: 'neutral'
};

function humanize(state: string): string {
  const s = state.toLowerCase().replace(/_/g, ' ');
  return s.charAt(0).toUpperCase() + s.slice(1);
}

export function ConversationStateIndicator({ state }: { state: string | null | undefined }) {
  const kind = conversationStateKind(state);
  const tone = TONE[conversationStateTone(state)];
  const icon =
    kind === 'live' ? (
      <span aria-hidden className='conversation-state-dot conversation-state-dot--live' style={{ color: 'currentColor' }} />
    ) : tone === 'danger' ? (
      <Icons.alertCircle size={14} />
    ) : tone === 'success' ? (
      <Icons.circleCheck size={14} />
    ) : (
      <Icons.circleDot size={14} />
    );
  return (
    <StatePill tone={tone} icon={icon}>
      {state ? humanize(state) : 'Unknown'}
    </StatePill>
  );
}
