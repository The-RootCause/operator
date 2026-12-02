'use client';

// Events tab: raw, uninterpreted index over the exact same event array the
// Transcript / Trace / X-Ray tabs render — every event in true chronological order on the left
// (human title + literal `event.type` + ms-precision clock), filterable by category chips with
// counts, and a click-to-inspect detail pane on the right (key facts + the raw event as a dark JSON
// block with Copy JSON). Read-only post-hoc inspection, not a live feed. Category taxonomy/icons
// are shared with the Trace tab via `./conversation-ui.tsx`.

import { useMemo, useState } from 'react';
import { Icons } from '@/components/icons';
import { Eyebrow } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { errorSummary, formatClockMs, formatMs, inlineValue } from '../lib/format';
import type { RichEvent } from '../lib/turns';
import { routingFlags } from '../lib/routing';
import { replyCheckOutcomeLabel } from '../lib/reply-check';
import { dottedEventName } from './trace-view';
import {
  CATEGORY_ICON,
  CATEGORY_LABEL,
  EVENT_CATEGORY,
  JsonDark,
  eventGlyph,
  eventHasError,
  eventTitle,
  type EventCategory
} from './conversation-ui';

const CATEGORIES: EventCategory[] = ['MESSAGE', 'LIFECYCLE', 'ROUTING', 'TOOL', 'KB', 'STATE', 'CHECK'];

/** Key/value facts shown for the selected event (exported for tests). */
export function factsOf(event: RichEvent): [string, string][] {
  const rows: [string, string][] = [];
  switch (event.type) {
    case 'message':
      rows.push(['Role', event.role]);
      if (event.role === 'assistant') rows.push(['Agent', event.agentName ?? event.agentSlug ?? '—']);
      rows.push(['Message id', event.messageId]);
      if (event.metadata?.source === 'function') {
        rows.push(['Source', `function: ${event.metadata.function?.slug ?? '—'}`]);
        if (event.metadata.function?.runId) rows.push(['Function run', event.metadata.function.runId]);
      }
      break;
    case 'tool_call':
      rows.push(['Tool', event.toolName ?? '—']);
      if (event.agentName || event.agentSlug) rows.push(['Agent', event.agentName ?? event.agentSlug ?? '—']);
      if (event.latencyMs != null) rows.push(['Latency', formatMs(event.latencyMs)]);
      if (event.error) rows.push(['Error', errorSummary(event.error)]);
      rows.push(['Trace', event.traceId]);
      break;
    case 'kb_retrieval':
      rows.push(['Sources', String(event.sourceCount)]);
      if (event.agentName || event.agentSlug) rows.push(['Agent', event.agentName ?? event.agentSlug ?? '—']);
      rows.push(['Trace', event.traceId]);
      break;
    case 'agent_transfer':
    case 'agent_return':
      rows.push(
        ['From', event.fromAgentName ?? event.fromAgentSlug ?? '—'],
        ['To', event.toAgentName ?? event.toAgentSlug ?? '—']
      );
      if (event.reason) rows.push(['Reason', event.reason]);
      if (routingFlags(event).length > 0) rows.push(['Flags', routingFlags(event).join(', ')]);
      rows.push(['Trace', event.traceId]);
      break;
    case 'reply_check':
      rows.push(['Outcome', replyCheckOutcomeLabel(event.outcome)]);
      if (event.agentName || event.agentSlug) rows.push(['Agent', event.agentName ?? event.agentSlug ?? '—']);
      rows.push(['Checks', (event.checks ?? []).join(', ') || '—']);
      rows.push(['Re-prompts', String(event.attempts ?? 0)]);
      (event.violations ?? []).forEach((v) => rows.push([`Draft · ${v.rule}`, v.message]));
      (event.finalViolations ?? []).forEach((v) => rows.push([`Delivered · ${v.rule}`, v.message]));
      if (event.latencyMs != null) rows.push(['Latency', formatMs(event.latencyMs)]);
      rows.push(['Trace', event.traceId]);
      break;
    case 'hop_cap_reached':
      rows.push(['Hops', `${event.hops} / ${event.maxHops}`], ['Last hop agent', event.agentName ?? event.agentSlug ?? '—']);
      rows.push(['Fallback reply', event.fallback ? 'yes — no hop produced text' : 'no']);
      rows.push(['Trace', event.traceId]);
      break;
    case 'state_update':
      rows.push(['Key', event.variableName], ['Before', inlineValue(event.beforeValue)], ['After', inlineValue(event.afterValue)]);
      break;
    case 'agent_invocation_start':
    case 'agent_invocation_end':
      rows.push(['Agent', event.agentName ?? event.agentSlug ?? '—'], ['Kind', event.isRoot ? 'Root turn' : 'Delegation']);
      if (event.type === 'agent_invocation_end') {
        if (event.latencyMs != null) rows.push(['Latency', formatMs(event.latencyMs)]);
        if (event.error) rows.push(['Error', errorSummary(event.error)]);
      }
      rows.push(['Trace', event.traceId]);
      break;
    case 'conversation_init':
      if (event.metadata) {
        for (const [k, v] of Object.entries(event.metadata)) rows.push([k, typeof v === 'string' ? v : inlineValue(v)]);
      }
      rows.push(['Trace', event.traceId]);
      break;
    case 'handoff': {
      rows.push(['Handoff', event.kind.replaceAll('_', ' ')]);
      const agent = event.detail?.agent as { name?: unknown } | undefined;
      if (agent && typeof agent.name === 'string') rows.push(['Human agent', agent.name]);
      const error = event.detail?.error;
      if (typeof error === 'string' && error) rows.push(['Error', errorSummary(error)]);
      rows.push(['Handoff id', event.handoffId]);
      break;
    }
  }
  rows.push(['Timestamp', event.timestamp]);
  return rows;
}

export function DebugEventsView({ events }: { events: RichEvent[] }) {
  const [categoryFilter, setCategoryFilter] = useState<'ALL' | EventCategory>('ALL');
  const [selectedIndex, setSelectedIndex] = useState<number | null>(events.length > 0 ? 0 : null);
  const [copied, setCopied] = useState(false);

  const counts = useMemo(() => {
    const c: Record<EventCategory, number> = { MESSAGE: 0, LIFECYCLE: 0, ROUTING: 0, TOOL: 0, KB: 0, STATE: 0, CHECK: 0 };
    events.forEach((e) => {
      const cat = EVENT_CATEGORY[e.type];
      if (cat) c[cat] += 1;
    });
    return c;
  }, [events]);

  const indexed = useMemo(() => events.map((event, index) => ({ event, index })), [events]);
  const filtered =
    categoryFilter === 'ALL' ? indexed : indexed.filter(({ event }) => EVENT_CATEGORY[event.type] === categoryFilter);

  // Derived, not effect-driven: if the selected row got filtered out of view, fall back to the
  // filtered list's first row instead of leaving the detail pane showing a now-hidden event.
  const effectiveIndex = filtered.some(({ index }) => index === selectedIndex) ? selectedIndex : (filtered[0]?.index ?? null);
  const selected = effectiveIndex !== null ? events[effectiveIndex] : undefined;

  async function copySelected() {
    if (!selected) return;
    try {
      await navigator.clipboard.writeText(JSON.stringify(selected, null, 2));
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch {
      // Clipboard unavailable (insecure context) — nothing to do; the JSON is visible below.
    }
  }

  return (
    <div className='flex min-h-0 flex-1'>
      <div className='bg-card border-border flex w-[460px] shrink-0 flex-col border-r'>
        <div className='border-border flex flex-wrap gap-1.5 border-b px-4 py-3'>
          {(['ALL', ...CATEGORIES] as const).map((c) => {
            const active = categoryFilter === c;
            const count = c === 'ALL' ? events.length : counts[c];
            const CatIcon = c === 'ALL' ? null : CATEGORY_ICON[c];
            return (
              <button
                key={c}
                type='button'
                onClick={() => setCategoryFilter(c)}
                className={cn(
                  'inline-flex h-[26px] items-center gap-1 rounded-full border px-2.5 text-xs transition-colors',
                  active
                    ? 'bg-inverse text-inverse-foreground border-inverse'
                    : count === 0
                      ? 'border-border text-ink-5'
                      : 'border-border text-ink-2 hover:bg-surface-subtle'
                )}
              >
                {CatIcon && <CatIcon size={13} />}
                {c === 'ALL' ? 'All' : CATEGORY_LABEL[c]} {count}
              </button>
            );
          })}
        </div>
        <div className='min-h-0 flex-1 overflow-y-auto'>
          {events.length === 0 ? (
            <div className='text-ink-4 px-5 py-8 text-center text-body'>Nothing recorded in this conversation yet.</div>
          ) : filtered.length === 0 ? (
            <div className='text-ink-4 px-5 py-8 text-center text-body'>No events in this category.</div>
          ) : (
            filtered.map(({ event, index }) => {
              const active = index === effectiveIndex;
              const error = eventHasError(event);
              const { Icon, className } = eventGlyph(event);
              return (
                <button
                  key={index}
                  type='button'
                  onClick={() => setSelectedIndex(index)}
                  aria-pressed={active}
                  className={cn(
                    'border-border relative flex w-full items-start gap-3 border-b px-5 py-3 text-left transition-colors',
                    active
                      ? error
                        ? 'bg-danger-soft before:bg-danger before:absolute before:inset-y-0 before:left-0 before:w-[3px]'
                        : 'bg-primary-softer before:bg-primary before:absolute before:inset-y-0 before:left-0 before:w-[3px]'
                      : 'hover:bg-surface-subtle'
                  )}
                >
                  <Icon size={17} className={cn('mt-0.5 shrink-0', className)} />
                  <div className='min-w-0 flex-1'>
                    <div className={cn('truncate text-body', error ? 'text-danger-text' : 'text-ink')}>{eventTitle(event)}</div>
                    <div className='text-ink-5 font-mono text-caption'>{dottedEventName(event)}</div>
                  </div>
                  <span className='text-ink-5 shrink-0 font-mono text-caption'>{formatClockMs(event.timestamp)}</span>
                </button>
              );
            })
          )}
        </div>
      </div>

      <div className='bg-card flex min-w-0 flex-1 flex-col gap-4 overflow-y-auto px-6 py-5'>
        {selected ? (
          <>
            <div className='flex items-center gap-2.5'>
              {(() => {
                const { Icon, className } = eventGlyph(selected);
                return <Icon size={20} className={className} />;
              })()}
              <h3
                className={cn(
                  'm-0 flex-1 truncate text-lg font-semibold',
                  eventHasError(selected) ? 'text-danger-text' : 'text-ink'
                )}
              >
                {eventTitle(selected)}
              </h3>
              <button
                type='button'
                onClick={copySelected}
                className='text-primary hover:text-primary-hover inline-flex items-center gap-1 text-body font-medium'
              >
                {copied ? <Icons.check size={14} /> : <Icons.copy size={14} />}
                {copied ? 'Copied' : 'Copy JSON'}
              </button>
            </div>
            <div className='grid grid-cols-[120px_1fr] gap-y-2 text-body'>
              {factsOf(selected).map(([k, v], i) => (
                <div key={`${k}-${i}`} className='contents'>
                  <span className='text-ink-4'>{k}</span>
                  <span
                    className={cn(
                      'break-all',
                      k === 'Error' ? 'text-danger-text' : k === 'Trace' ? 'text-primary-text font-mono text-xs' : 'text-ink'
                    )}
                  >
                    {v}
                  </span>
                </div>
              ))}
            </div>
            <Eyebrow>Raw event</Eyebrow>
            <JsonDark value={selected} className='min-h-[200px] flex-1 p-4 text-xs' />
          </>
        ) : (
          <div className='text-ink-4 m-auto text-body'>Select an event</div>
        )}
      </div>
    </div>
  );
}
