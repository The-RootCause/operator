'use client';

// Small presentational pieces shared by the conversation detail tabs (Transcript / Trace / X-Ray /
// Events) — event icon + tone taxonomy, the dark JSON block (design: dark-ink code panel →
// `bg-inverse`), mono `key: value` lines for tool inputs/outputs, and a status Pill wrapper. Pure
// presentation; no data fetching.

import type * as React from 'react';
import { Icons, type Icon } from '@/components/icons';
import { cn } from '@/lib/utils';
import { prettyJson } from '../lib/format';
import type { RichEvent, StatusPillTone } from '../lib/turns';
import { hopCapSummary, routingFlags, routingTitle } from '../lib/routing';
import { builtinToolGlyph } from '@/components/icons/file-type';
import { replyCheckOutcomeLabel, replyCheckSummary, replyCheckTextClass, replyCheckTone } from '../lib/reply-check';
import type { ReplyCheckTimelineEvent, ReplyCheckViolation } from '@/types/platform';

export type EventCategory = 'MESSAGE' | 'LIFECYCLE' | 'ROUTING' | 'TOOL' | 'KB' | 'STATE' | 'CHECK';

export const EVENT_CATEGORY: Record<RichEvent['type'], EventCategory> = {
  message: 'MESSAGE',
  tool_call: 'TOOL',
  kb_retrieval: 'KB',
  state_update: 'STATE',
  agent_invocation_start: 'LIFECYCLE',
  agent_invocation_end: 'LIFECYCLE',
  conversation_init: 'LIFECYCLE',
  handoff: 'LIFECYCLE',
  agent_transfer: 'ROUTING',
  agent_return: 'ROUTING',
  reply_check: 'CHECK',
  hop_cap_reached: 'ROUTING'
};

export const CATEGORY_LABEL: Record<EventCategory, string> = {
  MESSAGE: 'Messages',
  LIFECYCLE: 'Lifecycle',
  ROUTING: 'Routing',
  TOOL: 'Tools',
  KB: 'Knowledge',
  STATE: 'State',
  CHECK: 'Reply checks'
};

export const CATEGORY_ICON: Record<EventCategory, Icon> = {
  MESSAGE: Icons.chat,
  LIFECYCLE: Icons.refresh,
  ROUTING: Icons.east,
  TOOL: Icons.tools,
  KB: Icons.book,
  STATE: Icons.database,
  CHECK: Icons.rule
};

/** Glyphs `builtinToolGlyph` returns → their components (handoff, return, delegation). */
const BUILTIN_TOOL_ICONS: Record<NonNullable<ReturnType<typeof builtinToolGlyph>>, Icon> = {
  support_agent: Icons.supportAgent,
  undo: Icons.undo,
  fork_right: Icons.forkRight
};

export function eventHasError(event: RichEvent): boolean {
  return (event.type === 'tool_call' || event.type === 'agent_invocation_end') && Boolean(event.error);
}

/** Icon + text-color class for one event row (Trace tab event history / Events tab list). */
export function eventGlyph(event: RichEvent): { Icon: Icon; className: string } {
  if (eventHasError(event)) return { Icon: Icons.alertCircle, className: 'text-danger' };
  switch (event.type) {
    case 'message':
      return event.role === 'user'
        ? { Icon: Icons.chat, className: 'text-primary' }
        : { Icon: Icons.chatbot, className: 'text-brand' };
    case 'tool_call': {
      // Platform built-ins get their own glyph (handoff, delegation, return).
      const builtin = builtinToolGlyph(event.toolName);
      return { Icon: builtin ? BUILTIN_TOOL_ICONS[builtin] : Icons.tools, className: 'text-primary' };
    }
    case 'kb_retrieval':
      return { Icon: Icons.book, className: 'text-success' };
    case 'state_update':
      return { Icon: Icons.database, className: 'text-primary' };
    case 'agent_invocation_start':
      return event.isRoot ? { Icon: Icons.xray, className: 'text-brand' } : { Icon: Icons.split, className: 'text-primary' };
    case 'agent_invocation_end':
      return event.isRoot ? { Icon: Icons.circleCheck, className: 'text-success' } : { Icon: Icons.split, className: 'text-primary' };
    case 'conversation_init':
      return { Icon: Icons.play, className: 'text-ink-4' };
    case 'handoff':
      return { Icon: Icons.supportAgent, className: event.kind.includes('failed') ? 'text-danger' : 'text-success' };
    case 'agent_transfer':
      return { Icon: Icons.east, className: event.capped ? 'text-warning' : 'text-brand' };
    case 'agent_return':
      return { Icon: Icons.replay, className: 'text-brand' };
    case 'reply_check':
      return { Icon: Icons.rule, className: replyCheckTextClass(event) };
    case 'hop_cap_reached':
      return { Icon: Icons.info, className: 'text-ink-4' };
  }
}

/** Human one-line title for an event ("Oracle started its turn", "User: …"). */
export function eventTitle(event: RichEvent): string {
  switch (event.type) {
    case 'message': {
      const text = event.content ?? '';
      return `${event.role === 'user' ? 'User' : 'Agent'}: “${text.length > 70 ? `${text.slice(0, 69)}…` : text}”`;
    }
    case 'tool_call':
      return event.error ? `${event.toolName ?? 'Tool'} failed` : `Called ${event.toolName ?? 'tool'}`;
    case 'kb_retrieval':
      return `Retrieved ${event.sourceCount} source${event.sourceCount === 1 ? '' : 's'}`;
    case 'state_update':
      return `State ${event.variableName} updated`;
    case 'agent_invocation_start': {
      const name = event.agentName ?? event.agentSlug ?? 'Agent';
      return event.isRoot ? `${name} started its turn` : `Handed off to ${name}`;
    }
    case 'agent_invocation_end': {
      const name = event.agentName ?? event.agentSlug ?? 'Agent';
      if (event.error) return `${name} failed`;
      return event.isRoot ? `${name} finished its turn` : `${name} returned`;
    }
    case 'conversation_init':
      return 'Conversation started';
    case 'handoff':
      return `Human handoff ${event.kind.replaceAll('_', ' ')}`;
    case 'agent_transfer':
    case 'agent_return': {
      const flags = routingFlags(event);
      return flags.length > 0 ? `${routingTitle(event)} (${flags.join(', ')})` : routingTitle(event);
    }
    case 'reply_check':
      return replyCheckSummary(event);
    case 'hop_cap_reached':
      return hopCapSummary(event);
  }
}

/** Status pill tones (list + transcript: 12px, 2px 8px padding, 14px glyph). */
export const STATE_PILL_TONES: Record<StatusPillTone, string> = {
  success: 'bg-success-soft text-success-text',
  danger: 'bg-danger-soft text-danger',
  primary: 'bg-primary-soft text-primary-text',
  warning: 'bg-warning-soft text-warning-text',
  neutral: 'bg-surface-sunken text-ink-3'
};

export function StatePill({ tone, icon, children }: { tone: StatusPillTone; icon?: React.ReactNode; children: React.ReactNode }) {
  return (
    <span
      className={cn(
        'inline-flex shrink-0 items-center gap-[5px] rounded-full px-2 py-0.5 text-xs font-medium whitespace-nowrap',
        STATE_PILL_TONES[tone]
      )}
    >
      {icon}
      {children}
    </span>
  );
}

export function StatusPill({ label, tone, live }: { label: string; tone: StatusPillTone; live?: boolean }) {
  const icon =
    tone === 'success' ? (
      <Icons.circleCheck size={14} />
    ) : tone === 'danger' ? (
      <Icons.alertCircle size={14} />
    ) : live ? (
      <span className='conversation-state-dot conversation-state-dot--live' style={{ color: 'currentColor' }} />
    ) : (
      <Icons.circleDot size={14} />
    );
  return (
    <StatePill tone={tone} icon={icon}>
      {label}
    </StatePill>
  );
}

const JSON_KEY = /^(\s*)("(?:[^"\\]|\\.)*")(\s*:)(.*)$/;

/** The design's dark code panel (`bg-inverse`), JSON pretty-printed with keys tinted `brand-bright`. */
export function JsonDark({ value, className, maxHeight }: { value: unknown; className?: string; maxHeight?: number }) {
  const text = prettyJson(value);
  const lines = (text === '' ? 'null' : text).split('\n');
  return (
    <pre
      className={cn(
        'bg-inverse text-inverse-foreground/90 m-0 overflow-auto rounded-input p-3 font-mono text-label leading-[1.7] whitespace-pre-wrap break-words',
        className
      )}
      style={maxHeight ? { maxHeight } : undefined}
    >
      {lines.map((line, i) => {
        const m = JSON_KEY.exec(line);
        return (
          <span key={i}>
            {m ? (
              <>
                {m[1]}
                <span className='text-brand-bright'>{m[2]}</span>
                {m[3]}
                {m[4]}
              </>
            ) : (
              line
            )}
            {i < lines.length - 1 ? '\n' : null}
          </span>
        );
      })}
    </pre>
  );
}

/**
 * Mono `key: value` lines for a tool's arguments/result (the transcript's Input/Output columns). An
 * object renders one line per top-level key with the key tinted; anything else renders as JSON.
 */
export function KeyValueLines({ value, keyClassName = 'text-brand-text' }: { value: unknown; keyClassName?: string }) {
  if (value === null || value === undefined) return <span className='text-ink-5 font-mono text-xs'>—</span>;
  if (typeof value === 'object' && !Array.isArray(value)) {
    const entries = Object.entries(value as Record<string, unknown>);
    if (entries.length === 0) return <span className='text-ink-5 font-mono text-xs'>{'{}'}</span>;
    return (
      <div className='font-mono text-xs leading-[1.7] break-words'>
        {entries.map(([k, v]) => (
          <div key={k}>
            <span className={keyClassName}>{k}</span>
            <span className='text-ink-4'>: </span>
            <span className='text-ink'>{typeof v === 'string' ? JSON.stringify(v) : JSON.stringify(v)}</span>
          </div>
        ))}
      </div>
    );
  }
  return <pre className='text-ink m-0 font-mono text-xs leading-[1.7] whitespace-pre-wrap break-words'>{prettyJson(value)}</pre>;
}

/** Turn divider: `Turn 1 ───── 3.4s`. */
export function TurnRule({
  label,
  meta,
  active,
  onClick
}: {
  label: React.ReactNode;
  meta?: React.ReactNode;
  active?: boolean;
  onClick?: () => void;
}) {
  return (
    <button
      type='button'
      onClick={onClick}
      className='text-ink-4 flex w-full items-center gap-2.5 text-left text-xs'
      aria-pressed={active}
    >
      <span className={cn('text-ink text-meta font-semibold', onClick && 'hover:text-primary-text')}>{label}</span>
      <span className='bg-border h-px flex-1' />
      {meta && <span className='font-mono'>{meta}</span>}
    </button>
  );
}

function ViolationList({ title, violations }: { title: string; violations: ReplyCheckViolation[] }) {
  return (
    <div className='flex flex-col gap-1'>
      <span className='text-ink-4 text-2xs font-semibold tracking-eyebrow uppercase'>{title}</span>
      <ul className='m-0 flex list-none flex-col gap-1 p-0'>
        {violations.map((v, i) => (
          <li key={i} className='text-ink text-xs leading-normal break-words'>
            <span className='text-brand-text font-mono'>{v.rule}</span>
            <span className='text-ink-4'> · </span>
            {v.message}
          </li>
        ))}
      </ul>
    </div>
  );
}

/** Expanded detail of a `reply_check` event: outcome, rules that ran, violations draft vs delivered. */
export function ReplyCheckDetail({ event }: { event: ReplyCheckTimelineEvent }) {
  const violations = event.violations ?? [];
  const finalViolations = event.finalViolations ?? [];
  const meta = [
    event.attempts > 0 ? `${event.attempts} re-prompt${event.attempts === 1 ? '' : 's'}` : null,
    event.latencyMs != null ? `${event.latencyMs} ms` : null,
    event.tokensIn != null || event.tokensOut != null ? `${event.tokensIn ?? 0} → ${event.tokensOut ?? 0} tok` : null
  ].filter(Boolean);
  return (
    <div className='flex min-w-0 flex-col gap-2.5'>
      <div className='flex flex-wrap items-center gap-2'>
        <StatusPill label={replyCheckOutcomeLabel(event.outcome)} tone={replyCheckTone(event)} />
        {meta.length > 0 && <span className='text-ink-4 font-mono text-xs'>{meta.join(' · ')}</span>}
      </div>
      {(event.checks ?? []).length > 0 && (
        <div className='flex flex-wrap gap-1'>
          {event.checks.map((c) => (
            <span key={c} className='bg-surface-sunken text-ink-3 rounded-tag px-1.5 py-0.5 font-mono text-2xs'>
              {c}
            </span>
          ))}
        </div>
      )}
      {violations.length > 0 ? (
        <ViolationList title='Found on the draft' violations={violations} />
      ) : (
        <span className='text-ink-4 text-xs'>No violations found.</span>
      )}
      {finalViolations.length > 0 && <ViolationList title='Left on the delivered reply' violations={finalViolations} />}
      {event.outcome === 'error' && (
        <span className='text-ink-4 text-xs'>A check errored; the reply was sent unchanged (checks fail open).</span>
      )}
    </div>
  );
}
