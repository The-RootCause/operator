'use client';

// Transcript tab (the debug transcript): the conversation laid out turn
// by turn — a `Turn N ──── 3.40s` rule, the user's bubble on the right, then everything the agent
// did for that turn inside ONE bordered steps card under the agent avatar's timeline rail: hand-offs
// to subagents (with their own nested tool calls), expandable tool-call cards (Input | Output
// columns, latency, ok/error), state writes and KB retrievals, each stamped with its real offset
// from the turn start, and the agent's reply bubbles. Agent routing (docs/agent-routing.md): every
// reply and step names the agent that handled it, transfer/return markers sit between a turn's hops,
// and replies interleave with the steps by timestamp (a preface written before a transfer stays above
// the marker). The right rail shows the conversation's details, derived values and final state.
//
// Strictly read-only playback of already-fetched `TimelineEvent[]` — no composer, no `useChat`.
// Turn grouping / nesting / timing all come from `../lib/turns.ts` (+ `timeline-nesting.ts`'s
// delegation stack reconstruction — the backend flattens `parentTraceId` to the root, so nesting is
// recovered from start/end ordering). Steps and replies are interleaved by timestamp
// (`../lib/step-placement.ts`): a reply written before a hand-off sits above the steps that followed
// it. "Show steps" off collapses each run of consecutive steps into one "N steps" row that stays in
// its place (before or after the reply) and can be expanded on its own; transfer/return markers stay
// visible between those rows. Bubbles show the English
// translation instead of the original when the header's "Translate" switch is on (`translated-text.tsx`).
//
// Delegation replies stay collapsed behind a toggle on purpose: the root agent almost always relays
// the subagent's answer as its own message right below, so rendering both expanded shows the same
// text twice (the original duplicate-render bug this view's predecessor fixed).

import { useState } from 'react';
import { Icons } from '@/components/icons';
import type { IndexedEvent, Turn } from '../lib/turns';
import { OpeningMessages, PreambleRow, TurnView, openingMessagesOf } from './timeline-turn';
import { TranscriptRail, type TranscriptDetails } from './transcript-rail';

export type { TranscriptDetails } from './transcript-rail';

/* ------------------------------------------------------------------------------------------------
 * Tab body
 * --------------------------------------------------------------------------------------------- */

export function TimelineView({
  turns,
  preamble,
  agentName,
  showSteps,
  details
}: {
  turns: Turn[];
  preamble: IndexedEvent[];
  agentName: string;
  showSteps: boolean;
  /** Right-rail data; the rail is hidden without it. */
  details?: TranscriptDetails;
}) {
  const [selected, setSelected] = useState(0);
  const safeSelected = Math.min(selected, Math.max(turns.length - 1, 0));
  const openingMessages = openingMessagesOf(preamble);

  return (
    <div className='flex min-h-0 flex-1'>
      <div className='flex min-w-0 flex-1 flex-col gap-3.5 overflow-y-auto px-8 py-[22px]'>
        <PreambleRow preamble={preamble} />
        <OpeningMessages messages={openingMessages} agentName={agentName} />
        {turns.length === 0 && openingMessages.length === 0 ? (
          <div className='text-ink-4 flex flex-col items-center justify-center gap-2 py-16 text-center text-sm'>
            <Icons.chat size={28} />
            <p className='m-0'>Nothing recorded in this conversation yet.</p>
          </div>
        ) : (
          turns.map((turn) => (
            <TurnView
              key={turn.index}
              turn={turn}
              agentName={agentName}
              showSteps={showSteps}
              active={turn.index === safeSelected && turns.length > 1}
              onSelect={() => setSelected(turn.index)}
            />
          ))
        )}
        {/* Bottom breathing room so the last bubble never sits flush on the viewport edge. */}
        <div className='h-4 shrink-0' />
      </div>
      {details && <TranscriptRail details={details} />}
    </div>
  );
}
