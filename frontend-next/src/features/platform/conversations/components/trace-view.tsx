'use client';

// Trace tab (trace and events): a span tree with a proportional waterfall on top, the
// conversation's raw event history below (synced both ways with the selected span — clicking a span
// highlights the events it owns, clicking an event selects its span), and a span inspector on the
// right (Attributes | Input | Output | Raw).
//
// Spans come from `../lib/spans.ts` and only ever get a bar width from a genuinely recorded start
// AND end — root/delegation invocation start/end pairs and tool calls' `started_at + latency_ms`.
// State writes and KB retrievals are instants and render as a thin tick with no duration label.
// There are no per-model-call (`llm …`) spans: the backend traces a whole root turn as one
// `LLM_CALL` row, so the design's per-LLM rows have no honest equivalent and are omitted.

import { useMemo, useState } from 'react';
import { Icons, type Icon } from '@/components/icons';
import { Pill } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { errorSummary, formatClockMs, formatMs, formatOffset, formatShortOffset, inlineValue, truncate, ts } from '../lib/format';
import { buildSpans, findSpan, flattenSpans, spanDuration, type Span, type SpanKind } from '../lib/spans';
import type { RichEvent, Turn } from '../lib/turns';
import { hopCapSummary, routingSummary } from '../lib/routing';
import { replyCheckSummary } from '../lib/reply-check';
import {
  EVENT_CATEGORY,
  JsonDark,
  eventGlyph,
  type EventCategory
} from './conversation-ui';

const SPAN_ICON: Record<SpanKind, { Icon: Icon; className: string }> = {
  turn: { Icon: Icons.refresh, className: 'text-ink-2' },
  agent: { Icon: Icons.xray, className: 'text-brand' },
  delegation: { Icon: Icons.split, className: 'text-primary' },
  tool: { Icon: Icons.tools, className: 'text-primary' },
  kb: { Icon: Icons.book, className: 'text-success' },
  state: { Icon: Icons.database, className: 'text-primary' },
  routing: { Icon: Icons.east, className: 'text-brand' },
  check: { Icon: Icons.rule, className: 'text-warning' }
};

const BAR_CLASS: Record<SpanKind, string> = {
  turn: 'bg-ink-6',
  agent: 'bg-brand-border',
  delegation: 'bg-primary-border',
  tool: 'bg-primary',
  kb: 'bg-success',
  state: 'bg-ink-2',
  routing: 'bg-brand',
  check: 'bg-warning'
};

function eventSummary(event: RichEvent): string {
  switch (event.type) {
    case 'message':
      return `“${truncate(event.content ?? '', 90)}”`;
    case 'tool_call': {
      const args = event.arguments && typeof event.arguments === 'object' ? Object.entries(event.arguments as object) : [];
      const argText = args
        .slice(0, 2)
        .map(([k, v]) => `${k} ${inlineValue(v, 24)}`)
        .join(' · ');
      return event.error
        ? `${event.toolName ?? 'tool'} · ${truncate(errorSummary(event.error), 70)}`
        : `${event.toolName ?? 'tool'}${argText ? ` · ${argText}` : ''}${event.latencyMs != null ? ` · ${formatMs(event.latencyMs)}` : ''}`;
    }
    case 'kb_retrieval':
      return `${event.sourceCount} source${event.sourceCount === 1 ? '' : 's'}`;
    case 'state_update':
      return `${event.variableName} = ${inlineValue(event.afterValue)}`;
    case 'agent_invocation_start':
      return event.isRoot ? `${event.agentName ?? 'Agent'} started` : `→ ${event.agentName ?? event.agentSlug ?? 'subagent'}`;
    case 'agent_invocation_end': {
      const name = event.agentName ?? event.agentSlug ?? 'agent';
      return event.error ? `${name} failed · ${truncate(errorSummary(event.error), 60)}` : `${name} done · ${formatMs(event.latencyMs)}`;
    }
    case 'conversation_init':
      return 'conversation created';
    case 'handoff':
      return `handoff ${event.kind.replaceAll('_', ' ')}`;
    case 'agent_transfer':
    case 'agent_return':
      return routingSummary(event);
    case 'reply_check': {
      const found = event.violations ?? [];
      const rules = found.map((v) => v.rule).join(', ');
      return `${replyCheckSummary(event).replace('Reply check · ', '')}${rules ? ` · ${truncate(rules, 60)}` : ''}`;
    }
    case 'hop_cap_reached':
      return hopCapSummary(event);
  }
}

/* ------------------------------------------------------------------------------------------------
 * Waterfall
 * --------------------------------------------------------------------------------------------- */

function Waterfall({
  rows,
  axisStart,
  axisMs,
  selectedId,
  collapsed,
  onSelect,
  onToggle
}: {
  rows: Span[];
  axisStart: number;
  axisMs: number;
  selectedId: string | null;
  collapsed: Set<string>;
  onSelect: (id: string) => void;
  onToggle: (id: string) => void;
}) {
  const ticks = [0, 0.25, 0.5, 0.75, 1].map((f) => (f === 0 ? '0' : formatMs(axisMs * f).replace(' ', '')));
  return (
    <div className='bg-card border-border flex max-h-[46vh] shrink-0 flex-col border-b'>
      <div className='text-ink-5 border-surface-sunken grid grid-cols-[320px_1fr] border-b font-mono text-caption'>
        <div className='px-5 py-2'>Span</div>
        <div className='flex justify-between py-2 pr-4'>
          {ticks.map((t, i) => (
            <span key={i}>{t}</span>
          ))}
        </div>
      </div>
      <div className='overflow-y-auto pb-1.5'>
        {rows.map((span) => {
          const selected = span.id === selectedId;
          const { Icon, className } = SPAN_ICON[span.kind];
          const left = axisMs > 0 ? ((span.startMs - axisStart) / axisMs) * 100 : 0;
          const dur = spanDuration(span);
          const width = dur !== null && axisMs > 0 ? Math.max((dur / axisMs) * 100, 0.6) : 0;
          const labelRight = left + width > 82;
          // A bar spanning (nearly) the whole axis carries its label inside its right end (design: turn row).
          const labelInside = labelRight && left < 18;
          return (
            <div
              key={span.id}
              role='button'
              tabIndex={0}
              onClick={() => onSelect(span.id)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  onSelect(span.id);
                }
              }}
              className={cn(
                'relative grid cursor-pointer grid-cols-[320px_1fr] items-center text-meta transition-colors',
                selected
                  ? 'bg-primary-softer before:bg-primary before:absolute before:inset-y-0 before:left-0 before:w-[3px]'
                  : 'hover:bg-surface-subtle'
              )}
            >
              <div
                className={cn('flex min-w-0 items-center gap-1.5 py-[7px] pr-3', selected && 'font-semibold')}
                style={{ paddingLeft: 20 + span.depth * 18 }}
              >
                {span.children.length > 0 ? (
                  <button
                    type='button'
                    className='text-ink-4 -ml-0.5 flex'
                    aria-label={collapsed.has(span.id) ? 'Expand span' : 'Collapse span'}
                    onClick={(e) => {
                      e.stopPropagation();
                      onToggle(span.id);
                    }}
                  >
                    {collapsed.has(span.id) ? <Icons.chevronRight size={15} /> : <Icons.chevronDown size={15} />}
                  </button>
                ) : (
                  <span className='w-[13px] shrink-0' />
                )}
                <Icon size={15} className={cn('shrink-0', span.error ? 'text-danger' : className)} />
                <span className={cn('truncate', span.error ? 'text-danger-text' : 'text-ink')}>{span.label}</span>
              </div>
              <div className='relative mr-4 h-7'>
                {dur !== null ? (
                  <div
                    className={cn(
                      'absolute top-[9px] h-2.5 rounded-mark',
                      span.error ? 'bg-danger' : BAR_CLASS[span.kind],
                      span.open && 'opacity-60'
                    )}
                    style={{ left: `${left}%`, width: `${Math.min(width, 100 - left)}%` }}
                  />
                ) : (
                  <div
                    className={cn('absolute top-[7px] h-3.5 w-1 rounded-2xs', BAR_CLASS[span.kind])}
                    style={{ left: `${Math.min(left, 99.5)}%` }}
                  />
                )}
                {dur !== null && span.kind !== 'agent' && (
                  <span
                    className={cn(
                      'absolute top-1.5 font-mono text-caption whitespace-nowrap',
                      selected ? 'text-primary-text font-semibold' : labelInside && span.error ? 'text-danger-fg' : 'text-ink-2'
                    )}
                    style={
                      labelInside
                        ? { right: `calc(${Math.max(0, 100 - left - width)}% + 4px)` }
                        : labelRight
                          ? { right: `calc(${100 - left}% + 6px)` }
                          : { left: `calc(${left + width}% + 6px)` }
                    }
                  >
                    {formatMs(dur).replace(' ', '')}
                    {span.open ? '…' : ''}
                  </span>
                )}
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );
}

/* ------------------------------------------------------------------------------------------------
 * Event history
 * --------------------------------------------------------------------------------------------- */

const FILTERS: ('ALL' | EventCategory)[] = ['ALL', 'LIFECYCLE', 'ROUTING', 'TOOL', 'STATE', 'MESSAGE', 'KB', 'CHECK'];

/** The Trace tab's filter-chip wording (agent invocations are the model's turns). */
const FILTER_LABEL: Record<EventCategory, string> = {
  LIFECYCLE: 'Model',
  ROUTING: 'Routing',
  TOOL: 'Tool',
  STATE: 'State',
  MESSAGE: 'Messages',
  KB: 'Knowledge',
  CHECK: 'Reply checks'
};

/** Dotted event names as the design's history shows them (`message.user`, `tool.call`, …). */
export function dottedEventName(event: RichEvent): string {
  switch (event.type) {
    case 'message':
      return event.role === 'user' ? 'message.user' : 'message.agent';
    case 'tool_call':
      return event.error ? 'tool.call.error' : 'tool.call';
    case 'kb_retrieval':
      return 'kb.retrieval';
    case 'state_update':
      return 'state.changed';
    case 'agent_invocation_start':
      return event.isRoot ? 'agent.start' : 'delegation.start';
    case 'agent_invocation_end':
      return event.error ? (event.isRoot ? 'agent.error' : 'delegation.error') : event.isRoot ? 'agent.end' : 'delegation.end';
    case 'conversation_init':
      return 'conversation.init';
    case 'handoff':
      return `handoff.${event.kind}`;
    case 'agent_transfer':
      return event.capped ? 'agent.transfer.capped' : 'agent.transfer';
    case 'agent_return':
      return event.reset ? 'agent.reset' : event.oneShot ? 'agent.return.one_shot' : 'agent.return';
    case 'reply_check':
      return `reply_check.${event.outcome}`;
    case 'hop_cap_reached':
      return event.fallback ? 'agent.hop_cap.fallback' : 'agent.hop_cap';
  }
}

function EventHistory({
  items,
  axisStart,
  ownerOf,
  selectedId,
  onSelect
}: {
  items: { event: RichEvent; index: number }[];
  axisStart: number;
  ownerOf: Map<number, string>;
  selectedId: string | null;
  onSelect: (spanId: string) => void;
}) {
  const [filter, setFilter] = useState<'ALL' | EventCategory>('ALL');
  const visible = filter === 'ALL' ? items : items.filter(({ event }) => EVENT_CATEGORY[event.type] === filter);
  return (
    <div className='bg-card flex min-h-0 flex-1 flex-col'>
      <div className='border-surface-sunken flex flex-wrap items-center gap-2.5 border-b px-5 py-2.5 text-meta'>
        <span className='text-ink text-body font-semibold'>Event history</span>
        <span className='text-ink-5'>
          {items.length} event{items.length === 1 ? '' : 's'} · synced with the selected span
        </span>
        <span className='flex-1' />
        <div className='flex flex-wrap gap-1.5 text-label'>
          {FILTERS.filter(
            (f) => (f !== 'KB' && f !== 'ROUTING') || items.some(({ event }) => EVENT_CATEGORY[event.type] === f)
          ).map((f) => (
            <button
              key={f}
              type='button'
              onClick={() => setFilter(f)}
              className={cn(
                'rounded-full border px-2 py-0.5 transition-colors',
                filter === f ? 'bg-inverse text-inverse-foreground border-inverse' : 'border-border text-ink hover:bg-surface-subtle'
              )}
            >
              {f === 'ALL' ? 'All' : FILTER_LABEL[f]}
            </button>
          ))}
        </div>
      </div>
      <div className='min-h-0 flex-1 overflow-y-auto'>
        {visible.length === 0 ? (
          <div className='text-ink-4 px-5 py-6 text-body'>No events in this category.</div>
        ) : (
          visible.map(({ event, index }) => {
            const owner = ownerOf.get(index) ?? null;
            const synced = owner !== null && owner === selectedId;
            const { Icon, className } = eventGlyph(event);
            return (
              <button
                key={index}
                type='button'
                disabled={!owner}
                onClick={() => owner && onSelect(owner)}
                className={cn(
                  'grid w-full grid-cols-[110px_26px_200px_1fr] items-center text-left text-meta transition-colors',
                  synced ? 'bg-primary-softer' : 'hover:bg-surface-subtle'
                )}
              >
                <span className='text-ink-5 px-5 py-[7px] font-mono text-caption'>
                  {formatOffset(ts(event.timestamp) - axisStart)}
                </span>
                <Icon size={15} className={className} />
                <span className={cn('text-ink truncate font-mono text-label', synced && 'font-semibold')}>{dottedEventName(event)}</span>
                <span className='text-ink-2 truncate pr-5'>{eventSummary(event)}</span>
              </button>
            );
          })
        )}
      </div>
    </div>
  );
}

/* ------------------------------------------------------------------------------------------------
 * Inspector
 * --------------------------------------------------------------------------------------------- */

type InspectorTab = 'attributes' | 'input' | 'output' | 'raw';

function attributesOf(span: Span, axisStart: number): [string, string][] {
  const dur = spanDuration(span);
  const rows: [string, string][] = [['span.kind', span.kind]];
  if (span.traceId) rows.push(['trace_id', span.traceId]);
  rows.push(['started', `${formatClockMs(span.startMs)} (${formatShortOffset(span.startMs - axisStart)})`]);
  if (span.endMs !== null) rows.push(['ended', formatClockMs(span.endMs)]);
  rows.push(['duration', dur !== null ? `${formatMs(dur)}${span.open ? ' (no end recorded)' : ''}` : 'instant']);
  for (const e of span.events) {
    if (e.type === 'tool_call') {
      rows.push(['tool.name', e.toolName ?? '—']);
      if (e.latencyMs != null) rows.push(['latency_ms', String(e.latencyMs)]);
    }
    if (e.type === 'agent_invocation_start') {
      rows.push(['agent.slug', e.agentSlug ?? '—']);
      if (e.agentName) rows.push(['agent.name', e.agentName]);
      rows.push(['root', String(e.isRoot)]);
    }
    if (e.type === 'state_update') {
      rows.push(['state.key', e.variableName]);
      rows.push(['before', inlineValue(e.beforeValue)]);
      rows.push(['after', inlineValue(e.afterValue)]);
    }
    if (e.type === 'reply_check') {
      rows.push(['outcome', e.outcome]);
      rows.push(['checks', (e.checks ?? []).join(', ') || '—']);
      rows.push(['attempts', String(e.attempts ?? 0)]);
      (e.violations ?? []).forEach((v, i) => rows.push([`violation[${i}]`, `${v.rule}: ${v.message}`]));
      (e.finalViolations ?? []).forEach((v, i) => rows.push([`final_violation[${i}]`, `${v.rule}: ${v.message}`]));
      if (e.tokensIn != null) rows.push(['tokens_in', String(e.tokensIn)]);
      if (e.tokensOut != null) rows.push(['tokens_out', String(e.tokensOut)]);
    }
    if (e.type === 'kb_retrieval') {
      rows.push(['sources', String(e.sourceCount)]);
      (Array.isArray(e.sources) ? e.sources : []).forEach((s, i) => {
        if (s.score != null) rows.push([`source[${i}].score`, s.score.toFixed(3)]);
        if (s.rerankScore != null) rows.push([`source[${i}].rerank_score`, s.rerankScore.toFixed(3)]);
      });
    }
  }
  if (span.error) rows.push(['error', errorSummary(span.error)]);
  return rows;
}

function SpanInspector({ span, axisStart }: { span: Span | null; axisStart: number }) {
  const [tab, setTab] = useState<InspectorTab>('attributes');
  if (!span) {
    return (
      <aside className='bg-card border-border text-ink-4 flex shrink-0 items-center justify-center p-6 text-body max-lg:border-t lg:w-[380px] lg:border-l'>
        Select a span to inspect it.
      </aside>
    );
  }
  const { Icon, className } = SPAN_ICON[span.kind];
  const dur = spanDuration(span);
  const status = span.error
    ? { tone: 'danger' as const, label: 'Error' }
    : span.open
      ? { tone: 'primary' as const, label: 'Open' }
      : { tone: 'success' as const, label: 'OK' };
  return (
    <aside className='bg-card border-border flex shrink-0 flex-col overflow-y-auto max-lg:border-t lg:w-[380px] lg:border-l'>
      <div className='border-surface-sunken flex flex-col gap-2 border-b px-5 py-[18px]'>
        <div className='flex items-center gap-2'>
          <Icon size={20} className={span.error ? 'text-danger' : className} />
          <span className='text-ink flex-1 truncate font-mono text-title font-semibold'>{span.label}</span>
          <Pill tone={status.tone}>{status.label}</Pill>
        </div>
        <div className='text-ink-4 text-xs'>
          {span.parentLabel ? `Child of ${span.parentLabel} · ` : ''}started {formatShortOffset(span.startMs - axisStart)}
          {dur !== null ? ` · ${formatMs(dur)}` : ' · instant'}
        </div>
      </div>
      <nav className='border-surface-sunken text-ink-3 flex gap-[18px] border-b px-5 pt-2.5 text-meta'>
        {(['attributes', 'input', 'output', 'raw'] as InspectorTab[]).map((t) => (
          <button
            key={t}
            type='button'
            onClick={() => setTab(t)}
            aria-current={tab === t ? 'page' : undefined}
            className={cn(
              '-mb-px border-b-2 pb-2.5 transition-colors',
              tab === t ? 'border-primary text-ink font-medium' : 'hover:text-ink border-transparent'
            )}
          >
            {t[0].toUpperCase() + t.slice(1)}
          </button>
        ))}
      </nav>
      <div className='flex flex-col gap-3 px-5 py-3.5'>
        {tab === 'attributes' && (
          <>
            <div className='grid grid-cols-[130px_1fr] gap-y-[9px] text-meta'>
              {attributesOf(span, axisStart).map(([k, v], i) => (
                <div key={`${k}-${i}`} className='contents'>
                  <span className='text-ink-4'>{k}</span>
                  <span
                    className={cn(
                      'font-mono text-xs break-all',
                      k === 'error' ? 'text-danger-text' : k === 'trace_id' ? 'text-primary-text' : 'text-ink'
                    )}
                  >
                    {v}
                  </span>
                </div>
              ))}
            </div>
            {span.output !== undefined && span.output !== null && <JsonDark value={span.output} maxHeight={260} />}
          </>
        )}
        {tab === 'input' &&
          (span.input === undefined || span.input === null ? (
            <p className='text-ink-4 m-0 text-body'>No input recorded for this span.</p>
          ) : (
            <JsonDark value={span.input} />
          ))}
        {tab === 'output' &&
          (span.output === undefined || span.output === null ? (
            <p className='text-ink-4 m-0 text-body'>{span.error ? errorSummary(span.error) : 'No output recorded for this span.'}</p>
          ) : (
            <JsonDark value={span.output} />
          ))}
        {tab === 'raw' && <JsonDark value={span.events.length === 1 ? span.events[0] : span.events} />}
      </div>
    </aside>
  );
}

/* ------------------------------------------------------------------------------------------------
 * Tab body
 * --------------------------------------------------------------------------------------------- */

export function TraceView({
  events,
  turns,
  turnFilter
}: {
  events: RichEvent[];
  turns: Turn[];
  /** 0-based turn index, or `'all'`. */
  turnFilter: number | 'all';
}) {
  const shownTurns = useMemo(
    () => (turnFilter === 'all' ? turns : turns.filter((t) => t.index === turnFilter)),
    [turns, turnFilter]
  );
  const { roots, eventSpan } = useMemo(() => buildSpans(events, shownTurns), [events, shownTurns]);
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());
  const rows = flattenSpans(roots, collapsed);

  const axisStart = shownTurns.length ? Math.min(...shownTurns.map((t) => t.startMs)) : 0;
  const axisEnd = shownTurns.length ? Math.max(...shownTurns.map((t) => t.endMs)) : 0;
  const axisMs = Math.max(axisEnd - axisStart, 1);

  const defaultSpan = useMemo(() => {
    const all = flattenSpans(roots, new Set());
    return (all.find((s) => s.kind === 'tool') ?? all.find((s) => s.kind === 'agent') ?? all[0])?.id ?? null;
  }, [roots]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const effectiveId = findSpan(roots, selectedId) ? selectedId : defaultSpan;
  const selected = findSpan(roots, effectiveId);

  const historyItems = useMemo(() => shownTurns.flatMap((t) => t.events), [shownTurns]);

  if (turns.length === 0) {
    return (
      <div className='text-ink-4 flex flex-1 flex-col items-center justify-center gap-2 py-16 text-sm'>
        <Icons.timeline size={28} />
        Nothing traced in this conversation yet.
      </div>
    );
  }

  return (
    <div className='flex min-h-0 flex-1 flex-col lg:flex-row'>
      <div className='flex min-w-0 flex-1 flex-col'>
        <Waterfall
          rows={rows}
          axisStart={axisStart}
          axisMs={axisMs}
          selectedId={effectiveId}
          collapsed={collapsed}
          onSelect={setSelectedId}
          onToggle={(id) =>
            setCollapsed((prev) => {
              const next = new Set(prev);
              if (next.has(id)) next.delete(id);
              else next.add(id);
              return next;
            })
          }
        />
        <EventHistory
          items={historyItems}
          axisStart={axisStart}
          ownerOf={eventSpan}
          selectedId={effectiveId}
          onSelect={setSelectedId}
        />
      </div>
      <SpanInspector key={effectiveId ?? 'none'} span={selected} axisStart={axisStart} />
    </div>
  );
}
