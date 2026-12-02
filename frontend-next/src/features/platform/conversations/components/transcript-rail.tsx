'use client';

// Transcript tab's right rail (details, derived values, final state, agents) for `timeline-view.tsx`.

import type { ReactNode } from 'react';
import { Icons } from '@/components/icons';
import { Eyebrow } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import type { ActiveAgentView } from '@/types/platform';
import { agentLabel, deriveConversation } from '../lib/routing';
import { formatDateTime, inlineValue } from '../lib/format';

/* ------------------------------------------------------------------------------------------------
 * Right rail
 * --------------------------------------------------------------------------------------------- */

/** What the conversation detail view knows beyond the events (header facts + live lookups). */
export interface TranscriptDetails {
  conversationId: string;
  status: string;
  /** `conversations.current_state` (turn-state machine), when reported. */
  currentState?: string | null;
  createdAt: string;
  principal: string;
  rootAgent: { name: string; slug: string | null };
  /** `GET .../active-agent`; undefined while loading / unavailable. */
  activeAgent?: ActiveAgentView;
  /** Final conversation state (`GET .../state`, else replayed from the timeline). */
  finalState: Record<string, unknown>;
  /** Raw events, for the derived counts. */
  events: { type: string }[];
  metadata?: Record<string, string> | null;
}

function RailFacts({ rows }: { rows: [string, ReactNode][] }) {
  return (
    <div className='grid grid-cols-[110px_1fr] gap-x-3 gap-y-1.5 text-meta'>
      {rows.map(([k, v]) => (
        <div key={k} className='contents'>
          <span className='text-ink-4'>{k}</span>
          <span className='text-ink min-w-0 break-words'>{v}</span>
        </div>
      ))}
    </div>
  );
}

export function TranscriptRail({ details }: { details: TranscriptDetails }) {
  const derived = deriveConversation(details.events, details.rootAgent);
  const active = details.activeAgent;
  const transferred = Boolean(active && active.stack.length > 0);
  const stateEntries = Object.entries(details.finalState).toSorted(([a], [b]) =>
    a.localeCompare(b)
  );
  const metadataEntries = Object.entries(details.metadata ?? {});

  const facts: [string, ReactNode][] = [
    [
      'Status',
      details.currentState
        ? `${details.status} · ${details.currentState.toLowerCase().replaceAll('_', ' ')}`
        : details.status
    ],
    ['Started', formatDateTime(details.createdAt)],
    ['User', details.principal],
    ['Root agent', details.rootAgent.name],
    [
      'Active agent',
      active ? (
        <span key='active' className={cn(transferred && 'text-brand-text font-medium')}>
          {agentLabel(active.activeAgent)}
          {transferred && active.stack.at(-1)?.reason ? (
            <span className='text-ink-4 font-normal'> — {active.stack.at(-1)?.reason}</span>
          ) : null}
        </span>
      ) : (
        '—'
      )
    ]
  ];
  const counts: [string, ReactNode][] = [
    ['Messages', `${derived.messages} (${derived.userMessages} user · ${derived.replies} agent)`],
    [
      'Tool calls',
      derived.toolErrors > 0
        ? `${derived.toolCalls} (${derived.toolErrors} failed)`
        : String(derived.toolCalls)
    ],
    ['Retrievals', String(derived.kbRetrievals)],
    ['State writes', String(derived.stateWrites)],
    ['Hand-offs', String(derived.delegations)],
    [
      'Transfers',
      `${derived.transfers} · ${derived.returns} return${derived.returns === 1 ? '' : 's'}`
    ]
  ];

  return (
    <aside className='bg-card border-border hidden w-[385px] shrink-0 flex-col gap-4 overflow-y-auto border-l p-[22px] lg:flex'>
      <Eyebrow>Details</Eyebrow>
      <RailFacts rows={facts} />
      {metadataEntries.length > 0 && (
        <RailFacts rows={metadataEntries.map(([k, v]): [string, ReactNode] => [k, String(v)])} />
      )}

      <div className='bg-surface-sunken h-px' />
      <Eyebrow>Derived values</Eyebrow>
      <RailFacts rows={counts} />

      <div className='bg-surface-sunken h-px' />
      <Eyebrow>Final state</Eyebrow>
      {stateEntries.length === 0 ? (
        <p className='text-ink-4 m-0 text-meta'>No conversation state.</p>
      ) : (
        <div className='flex flex-col gap-1.5 font-mono text-xs'>
          {stateEntries.map(([key, value]) => (
            <div key={key} className='bg-surface-sunken flex gap-2 rounded-nav px-2 py-1.5'>
              <span className='text-ink-3 truncate'>{key}</span>
              <span className='text-ink ml-auto truncate' title={inlineValue(value, 400)}>
                {inlineValue(value, 40)}
              </span>
            </div>
          ))}
        </div>
      )}

      <div className='bg-surface-sunken h-px' />
      <Eyebrow>Agents involved</Eyebrow>
      <div className='flex flex-col gap-2 text-body'>
        {derived.agents.map((a) => (
          <div key={a.key} className='flex items-center gap-2'>
            {a.role === 'root' ? (
              <Icons.xray size={17} className='text-brand' />
            ) : a.role === 'transfer' ? (
              <Icons.east size={17} className='text-brand' />
            ) : (
              <Icons.agents size={17} className='text-primary' />
            )}
            <span className='text-ink truncate'>{a.name}</span>
            <span className='text-ink-5 ml-auto text-xs whitespace-nowrap'>
              {a.role === 'delegate'
                ? `${a.count} hand-off${a.count === 1 ? '' : 's'}`
                : `${a.count} repl${a.count === 1 ? 'y' : 'ies'}`}
            </span>
          </div>
        ))}
      </div>
    </aside>
  );
}
