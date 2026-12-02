// Classifies a conversation's live/turn-state string into the two things
// `ConversationStateIndicator` needs: whether to ripple (live-ish, still in flight) or sit static
// (terminal/unknown), and which of the shared 5-tone semantic palette (`STATUS_COLORS`) to badge it
// with. Reads `record.currentState ?? record.status` at the call site (see
// `conversations-list-view.tsx`) so this degrades gracefully to today's always-`'ACTIVE'` legacy
// `status` field until the concurrent backend pass (`conversations.current_state`) actually lands
// and gets populated — see `types/platform.ts`'s `ConversationSummary.currentState` doc comment.
//
// PROVISIONAL: exact state strings (`IDLE | RUNNING | WAITING_ON_TOOL | DELEGATING | ERRORED`) are
// per the plan this was built against, not yet verified against a live backend response. An
// unrecognized state string — a genuinely new enum value, or the legacy `'ACTIVE'`/anything else the
// old dead `status` column ever held — always classifies as `'static'`/`'neutral'`, never `'live'`:
// a safe default, since rippling for a state this classifier doesn't confidently recognize as
// in-flight would be misleading.

import type { StatusTone } from '@/components/platform/status-colors';

export type ConversationStateKind = 'live' | 'static';

const LIVE_STATES = new Set(['RUNNING', 'WAITING_ON_TOOL', 'DELEGATING']);

export function conversationStateKind(state: string | null | undefined): ConversationStateKind {
  if (!state) return 'static';
  return LIVE_STATES.has(state.toUpperCase()) ? 'live' : 'static';
}

export function conversationStateTone(state: string | null | undefined): StatusTone {
  switch (state?.toUpperCase()) {
    case 'RUNNING':
      return 'primary';
    case 'WAITING_ON_TOOL':
    case 'DELEGATING':
      return 'attention';
    case 'ERRORED':
      return 'bad';
    case 'IDLE':
    default:
      return 'neutral';
  }
}
