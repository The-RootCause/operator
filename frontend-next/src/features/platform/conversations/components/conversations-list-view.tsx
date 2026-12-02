'use client';

// Environment-scoped, filterable conversations list (2026-11 redesign). Conversations
// belong to the project/environment, not to one agent (a conversation's root agent is one
// dimension; a subagent never has its own conversations, only delegation edges inside a turn).
//
// Layout (measured from the design markup): a filter row of 34px chips — search (300px) · Errored ·
// Agent · Tool used · date — above a bordered card holding a CSS-grid table (`120px 1.8fr 130px
// 160px 120px 90px 120px`: Status · Last message · Agent · Path · Messages · Duration · Started)
// with whole-row click into the debug view, a "Showing N of M" footer with square pager buttons,
// and a small legend for the Path glyphs underneath.
//
// Filters: agent (root → `agentId`, subagent → `subagentSlug`) / tool / date range stay genuinely
// SERVER-side (nuqs URL state feeding the `useSuspenseQuery` params — `hasActiveFilters` still
// distinguishes "no data" from "filters matched nothing"). Free-text search (`?q=`) and the Errored
// chip (`?status=errored`) are client-side over the loaded rows — the backend has neither param.
// Tool/agent option lists come from what's actually present in the loaded rows / the env's real
// agents (no "list distinct" endpoint exists).
//
// Honest-data notes vs the design: the API returns the LAST message preview, not the first (column
// says so); the errored sub-line is the real recorded error, read from that conversation's timeline
// (one cached query per errored row on the current page — the summary DTO carries no error text);
// "Duration" is first→last recorded activity (`lastActivityAt - createdAt`), not a measured run
// time; Path is composition (entry agent → delegated subagents → tools used), not a strict order.

import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { conversationsQueryOptions, conversationTimelineQueryOptions } from '../api/queries';
import type { ConversationFilters } from '../api/service';
import { ConversationStateIndicator } from './conversation-state-indicator';
import { conversationStateKind } from '../lib/conversation-state';
import { METADATA_COLUMNS, metadataCellValue } from '../lib/metadata-columns';
import { errorSummary, formatWhen } from '../lib/format';
import { describeRunError } from '../lib/run-errors';
import { modelConfigsQueryOptions } from '@/features/platform/model-configs/api/queries';
import type { ConversationSummary, TimelineEvent } from '@/types/platform';
import { useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { Button, DatePicker, Dropdown, Popover, Tooltip, type MenuProps } from 'antd';
import dayjs from 'dayjs';
import { useRouter } from 'next/navigation';
import { parseAsInteger, parseAsIsoDateTime, parseAsString, useQueryStates } from 'nuqs';
import * as React from 'react';
import { tracesUrl } from '../lib/traces-url';

const { RangePicker } = DatePicker;

const PAGE_SIZE = 20;
/** External trace viewer; only shown when NEXT_PUBLIC_TRACES_URL_TEMPLATE has no per-conversation placeholders. */
const TRACES_URL = tracesUrl({});
const GRID_BASE = '120px minmax(0,1.8fr) 130px 160px 120px 90px 120px';
const GRID = METADATA_COLUMNS.length > 0 ? `${GRID_BASE} repeat(${METADATA_COLUMNS.length}, 120px)` : GRID_BASE;

const HEAD = 'bg-surface-subtle text-ink-5 py-[11px] text-caption font-medium tracking-eyebrow uppercase';
const CELL = 'border-surface-sunken flex h-full items-center border-t';

const CHIP =
  'inline-flex h-[34px] items-center gap-1.5 rounded-button border px-3 text-body whitespace-nowrap transition-colors';
const CHIP_IDLE = 'bg-card border-border text-ink-2 hover:border-border-strong';
const CHIP_ON = 'bg-primary-softer border-primary-border text-primary-text font-medium';

function isErrored(c: ConversationSummary) {
  return (c.currentState ?? '').toUpperCase() === 'ERRORED';
}

function PathCell({ record }: { record: ConversationSummary }) {
  const errored = isErrored(record);
  const steps: React.ReactNode[] = [
    <Tooltip key='root' title={record.agentName ?? 'Entry agent'}>
      <Icons.xray size={16} className={errored ? 'text-ink-5' : 'text-brand'} />
    </Tooltip>
  ];
  for (const slug of record.delegatedAgentSlugs) {
    steps.push(
      <Tooltip key={`s-${slug}`} title={`Delegated to ${slug}`}>
        <Icons.agents size={16} className='text-primary' />
      </Tooltip>
    );
  }
  if (record.toolsUsed.length > 0) {
    steps.push(
      <Tooltip key='tools' title={`Tools: ${record.toolsUsed.join(', ')}`}>
        <span className='text-ink-4 inline-flex items-center gap-0.5'>
          <Icons.tools size={16} />
          {record.toolsUsed.length > 1 && <span className='font-mono text-caption'>{record.toolsUsed.length}</span>}
        </span>
      </Tooltip>
    );
  }
  if (errored) {
    steps.push(
      <Tooltip key='err' title='Stopped by error'>
        <Icons.circleX size={16} className='text-danger' />
      </Tooltip>
    );
  }
  return (
    <>
      {steps.map((step, i) => (
        <React.Fragment key={i}>
          {i > 0 && <Icons.arrowRight size={14} className='text-ink-5' />}
          {step}
        </React.Fragment>
      ))}
    </>
  );
}

/** Latest recorded error in a conversation timeline (a failed agent turn or tool call). */
function lastError(events: TimelineEvent[] | undefined, provider: string | null | undefined): string | null {
  if (!events) return null;
  for (let i = events.length - 1; i >= 0; i--) {
    const e = events[i] as TimelineEvent & { error?: string | null };
    if ((e.type === 'agent_invocation_end' || e.type === 'tool_call') && e.error)
      return describeRunError(e.error, provider, errorSummary(e.error));
  }
  return null;
}

/** "0.2s" — the design's one-decimal seconds duration. */
function formatSeconds(ms: number): string {
  return `${(ms / 1000).toFixed(1)}s`;
}

/**
 * Every conversation in an environment, most-recent-first, across every agent — the entry point
 * into the read-only debug view at `./[conversationId]`.
 */
export function ConversationsListView({
  orgId,
  projectId,
  envId
}: {
  orgId: string;
  projectId: string;
  envId: string;
}) {
  const router = useRouter();
  const [params, setParams] = useQueryStates({
    q: parseAsString,
    status: parseAsString,
    agentId: parseAsString,
    toolName: parseAsString,
    subagentSlug: parseAsString,
    from: parseAsIsoDateTime,
    to: parseAsIsoDateTime,
    page: parseAsInteger
  });
  const [dateOpen, setDateOpen] = React.useState(false);

  const { data: agents } = useQuery(agentsQueryOptions(envId));
  const { data: modelConfigs } = useQuery(modelConfigsQueryOptions(projectId));

  const filters: ConversationFilters = {
    ...(params.agentId && { agentId: params.agentId }),
    ...(params.toolName && { toolName: params.toolName }),
    ...(params.subagentSlug && { subagentSlug: params.subagentSlug }),
    ...(params.from && { from: params.from.toISOString() }),
    ...(params.to && { to: params.to.toISOString() })
  };

  // Poll only while a loaded row is in a live turn-state (see `../lib/conversation-state.ts`).
  const { data: conversations } = useSuspenseQuery({
    ...conversationsQueryOptions(envId, filters),
    refetchInterval: (query) => {
      const data = query.state.data;
      if (!data) return false;
      return data.some((c) => conversationStateKind(c.currentState ?? c.status) === 'live') ? 9000 : false;
    }
  });

  const search = (params.q ?? '').trim().toLowerCase();
  const erroredOnly = params.status === 'errored';
  const rows = React.useMemo(
    () =>
      conversations
        .filter((c) => !erroredOnly || isErrored(c))
        .filter(
          (c) =>
            !search ||
            c.id.toLowerCase().includes(search) ||
            (c.lastMessagePreview ?? '').toLowerCase().includes(search) ||
            (c.agentName ?? '').toLowerCase().includes(search)
        )
        .toSorted((a, b) => new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime()),
    [conversations, search, erroredOnly]
  );
  const hasActiveFilters = Object.keys(filters).length > 0 || search.length > 0 || erroredOnly;

  const pageCount = Math.max(1, Math.ceil(rows.length / PAGE_SIZE));
  const page = Math.min(Math.max(params.page ?? 1, 1), pageCount);
  const pageRows = rows.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE);

  // Real error text for the errored rows on this page (the summary DTO has none).
  const erroredIds = pageRows.filter(isErrored).map((c) => c.id);
  const errorTimelines = useQueries({
    queries: erroredIds.map((id) => ({ ...conversationTimelineQueryOptions(id), staleTime: 60_000 }))
  });
  const providerOf = (agentId: string) => {
    const cfgId = agents?.find((a) => a.id === agentId)?.modelConfigId;
    return modelConfigs?.find((m) => m.id === cfgId)?.provider;
  };
  const errorById = new Map<string, string | null>(
    erroredIds.map((id, i) => [
      id,
      lastError(errorTimelines[i]?.data?.events as TimelineEvent[] | undefined, providerOf(errorTimelines[i]?.data?.agentId ?? ''))
    ])
  );

  const toolNames = React.useMemo(() => {
    const set = new Set<string>();
    for (const c of conversations) for (const t of c.toolsUsed) set.add(t);
    if (params.toolName) set.add(params.toolName);
    return Array.from(set).toSorted((a, b) => a.localeCompare(b));
  }, [conversations, params.toolName]);

  const agentList = agents ?? [];
  const selectedAgentName = params.agentId
    ? (agentList.find((a) => a.id === params.agentId)?.name ?? 'Agent')
    : params.subagentSlug
      ? (agentList.find((a) => a.slug === params.subagentSlug)?.name ?? params.subagentSlug)
      : null;

  const agentMenu: MenuProps = {
    selectable: true,
    selectedKeys: params.agentId ? [`root:${params.agentId}`] : params.subagentSlug ? [`sub:${params.subagentSlug}`] : [],
    items: [
      ...agentList.map((a) => ({
        key: a.parentAgentId ? `sub:${a.slug}` : `root:${a.id}`,
        icon: a.parentAgentId ? <Icons.agents size={15} className='text-primary' /> : <Icons.xray size={15} className='text-brand' />,
        label: a.name
      })),
      ...(selectedAgentName ? [{ type: 'divider' as const }, { key: 'clear', label: 'Any agent' }] : [])
    ],
    onClick: ({ key }) => {
      if (key === 'clear') void setParams({ agentId: null, subagentSlug: null, page: null });
      else if (key.startsWith('root:')) void setParams({ agentId: key.slice(5), subagentSlug: null, page: null });
      else void setParams({ subagentSlug: key.slice(4), agentId: null, page: null });
    }
  };

  const toolMenu: MenuProps = {
    selectable: true,
    selectedKeys: params.toolName ? [params.toolName] : [],
    items:
      toolNames.length === 0
        ? [{ key: '__none', label: 'No tool calls in these conversations', disabled: true }]
        : [
            ...toolNames.map((t) => ({ key: t, label: <span className='font-mono text-meta'>{t}</span> })),
            ...(params.toolName ? [{ type: 'divider' as const }, { key: '__clear', label: 'Any tool' }] : [])
          ],
    onClick: ({ key }) => void setParams({ toolName: key === '__clear' ? null : key, page: null })
  };

  const rangeMs = params.from && params.to ? params.to.getTime() - params.from.getTime() : null;
  const presets = [
    { label: 'Last hour', ms: 3_600_000 },
    { label: 'Last 24 hours', ms: 86_400_000 },
    { label: 'Last 7 days', ms: 7 * 86_400_000 }
  ];
  const activePreset = rangeMs !== null ? presets.find((p) => Math.abs(rangeMs - p.ms) < 60_000) : undefined;
  const dateLabel = !params.from || !params.to
    ? 'Any time'
    : (activePreset?.label ?? `${dayjs(params.from).format('MMM D, HH:mm')} – ${dayjs(params.to).format('MMM D, HH:mm')}`);

  const base = `/orgs/${orgId}/projects/${projectId}/env/${envId}/conversations`;

  return (
    <div className='flex flex-col gap-5'>
      <div className='flex flex-wrap items-end justify-between gap-x-4 gap-y-3'>
        <div className='flex flex-col gap-2'>
          <h2 className='text-ink text-display leading-none font-semibold tracking-tight'>Conversations</h2>
          <div className='text-ink-3 text-body'>Every conversation on this branch, across all agents.</div>
        </div>
        {TRACES_URL && (
          <a href={TRACES_URL} target='_blank' rel='noreferrer'>
            <Button className='gap-1.5' icon={<Icons.externalLink size={17} />}>
              Open traces
            </Button>
          </a>
        )}
      </div>
      <div className='flex flex-wrap gap-2 text-body'>
        <label className='bg-card border-border text-ink-5 focus-within:border-primary flex h-[34px] w-[300px] items-center gap-2 rounded-button border px-2.5'>
          <Icons.search size={17} className='shrink-0' />
          <input
            value={params.q ?? ''}
            onChange={(e) => void setParams({ q: e.target.value || null, page: null })}
            placeholder='Search messages or IDs'
            className='text-ink placeholder:text-ink-5 min-w-0 flex-1 bg-transparent text-body outline-none'
          />
          {params.q && (
            <button type='button' aria-label='Clear search' onClick={() => void setParams({ q: null, page: null })}>
              <Icons.close size={15} />
            </button>
          )}
        </label>

        <button
          type='button'
          onClick={() => void setParams({ status: erroredOnly ? null : 'errored', page: null })}
          aria-pressed={erroredOnly}
          className={cn(CHIP, erroredOnly ? 'bg-danger-soft border-danger-border text-danger-text font-medium' : CHIP_IDLE)}
        >
          <Icons.alertCircle size={17} />
          Errored
          {erroredOnly && <Icons.close size={15} />}
        </button>

        <Dropdown menu={agentMenu} trigger={['click']}>
          <button type='button' className={cn(CHIP, selectedAgentName ? CHIP_ON : CHIP_IDLE)}>
            <Icons.agents size={17} />
            {selectedAgentName ?? 'Agent'}
          </button>
        </Dropdown>

        <Dropdown menu={toolMenu} trigger={['click']}>
          <button type='button' className={cn(CHIP, params.toolName ? CHIP_ON : CHIP_IDLE)}>
            <Icons.tools size={17} />
            {params.toolName ? <span className='font-mono text-meta'>{params.toolName}</span> : 'Tool used'}
          </button>
        </Dropdown>

        <Popover
          open={dateOpen}
          onOpenChange={setDateOpen}
          trigger='click'
          placement='bottomLeft'
          content={
            <div className='flex w-[300px] flex-col gap-2.5'>
              <div className='flex flex-wrap gap-1.5'>
                {presets.map((p) => (
                  <button
                    key={p.label}
                    type='button'
                    onClick={() => {
                      const to = new Date();
                      void setParams({ from: new Date(to.getTime() - p.ms), to, page: null });
                      setDateOpen(false);
                    }}
                    className={cn(
                      'h-7 rounded-nav border px-2.5 text-meta',
                      activePreset?.label === p.label ? CHIP_ON : CHIP_IDLE
                    )}
                  >
                    {p.label}
                  </button>
                ))}
              </div>
              <RangePicker
                showTime
                className='w-full'
                value={params.from && params.to ? [dayjs(params.from), dayjs(params.to)] : null}
                onChange={(dates) => {
                  if (!dates || !dates[0] || !dates[1]) {
                    void setParams({ from: null, to: null, page: null });
                    return;
                  }
                  void setParams({ from: dates[0].toDate(), to: dates[1].toDate(), page: null });
                }}
              />
              {params.from && (
                <button
                  type='button'
                  className='text-primary-text self-start text-meta'
                  onClick={() => {
                    void setParams({ from: null, to: null, page: null });
                    setDateOpen(false);
                  }}
                >
                  Clear date filter
                </button>
              )}
            </div>
          }
        >
          <button type='button' className={cn(CHIP, params.from ? CHIP_ON : CHIP_IDLE)}>
            <Icons.calendar size={17} />
            {dateLabel}
          </button>
        </Popover>
      </div>

      <div className='bg-card border-border overflow-hidden rounded-card border'>
        <div className='grid items-center text-body' style={{ gridTemplateColumns: GRID }} role='table'>
          <div className={cn(HEAD, 'px-5')}>Status</div>
          <div className={HEAD}>Last message</div>
          <div className={HEAD}>Agent</div>
          <div className={HEAD}>Path</div>
          <div className={HEAD}>Messages</div>
          <div className={HEAD}>
            <Tooltip title='First to last recorded activity'>Duration</Tooltip>
          </div>
          <div className={cn(HEAD, 'pr-5')}>Started</div>
          {METADATA_COLUMNS.map((m) => (
            <div key={m.key} className={cn(HEAD, 'pr-5')}>
              {m.header}
            </div>
          ))}

          {pageRows.map((record) => {
            const errored = isErrored(record);
            const live = conversationStateKind(record.currentState ?? record.status) === 'live';
            const ms = new Date(record.lastActivityAt).getTime() - new Date(record.createdAt).getTime();
            const error = errorById.get(record.id);
            return (
              <div
                key={record.id}
                role='row'
                tabIndex={0}
                onClick={() => router.push(`${base}/${record.id}`)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') router.push(`${base}/${record.id}`);
                }}
                className='group hover:[&>div]:bg-hover-wash col-span-full grid cursor-pointer grid-cols-subgrid items-stretch outline-none'
              >
                <div className='border-surface-sunken border-t px-5 py-3.5'>
                  <ConversationStateIndicator state={record.currentState ?? record.status} />
                </div>
                <div className='border-surface-sunken flex min-w-0 flex-col justify-center gap-0.5 border-t py-3.5 pr-4'>
                  <div className={cn('truncate font-medium', record.lastMessagePreview ? 'text-ink' : 'text-ink-5')}>
                    {record.lastMessagePreview ?? 'No messages yet'}
                  </div>
                  {errored ? (
                    <div className='text-danger truncate text-xs' title={error ?? undefined}>
                      {error ?? 'Last turn failed'}
                    </div>
                  ) : (
                    <div className='text-ink-4 truncate font-mono text-caption'>{record.id.slice(0, 8)}</div>
                  )}
                </div>
                <div className={cn(CELL, 'text-ink min-w-0 truncate pr-3')}>{record.agentName ?? '—'}</div>
                <div className={cn(CELL, 'gap-1')}>
                  <PathCell record={record} />
                </div>
                <div className={cn(CELL, 'text-ink-2 gap-1')}>
                  <Icons.chat size={16} className='text-ink-4' />
                  {record.messageCount}
                </div>
                <div className={cn(CELL, 'text-ink-2 font-mono text-xs')}>
                  {live || !(Number.isFinite(ms) && ms > 0) ? '—' : formatSeconds(ms)}
                </div>
                <div className={cn(CELL, 'text-ink-5 text-xs whitespace-nowrap')} title={new Date(record.createdAt).toLocaleString()}>
                  {formatWhen(record.createdAt)}
                </div>
                {METADATA_COLUMNS.map((m) => (
                  <div key={m.key} className={cn(CELL, 'text-ink-2 pr-5')}>
                    {metadataCellValue(record, m.key)}
                  </div>
                ))}
              </div>
            );
          })}
        </div>

        {pageRows.length === 0 && (
          <div className='border-surface-sunken flex flex-col items-center gap-1 border-t px-5 py-12 text-center'>
            <span className='text-ink text-sm font-medium'>
              {hasActiveFilters ? 'No conversations match your filters' : 'No conversations yet'}
            </span>
            <span className='text-ink-4 text-body'>
              {hasActiveFilters
                ? 'Try a different search, agent, tool, or date range.'
                : 'Conversations with any agent in this environment will show up here.'}
            </span>
          </div>
        )}

        <div className='border-surface-sunken text-ink-3 flex items-center justify-between border-t px-5 py-3 text-meta'>
          <div>
            Showing {pageRows.length} of {rows.length}
          </div>
          <div className='flex gap-1.5'>
            <button
              type='button'
              aria-label='Previous page'
              disabled={page <= 1}
              onClick={() => void setParams({ page: page - 1 > 1 ? page - 1 : null })}
              className='border-border text-ink-2 hover:bg-hover-wash flex size-[30px] items-center justify-center rounded-nav border disabled:opacity-50'
            >
              <Icons.chevronLeft size={17} />
            </button>
            <button
              type='button'
              aria-label='Next page'
              disabled={page >= pageCount}
              onClick={() => void setParams({ page: page + 1 })}
              className='border-border text-ink-2 hover:bg-hover-wash flex size-[30px] items-center justify-center rounded-nav border disabled:opacity-50'
            >
              <Icons.chevronRight size={17} />
            </button>
          </div>
        </div>
      </div>

      <div className='text-ink-3 flex items-center gap-4 text-xs'>
        <span className='flex items-center gap-1'>
          <Icons.xray size={15} className='text-brand' /> Main agent
        </span>
        <span className='flex items-center gap-1'>
          <Icons.agents size={15} className='text-primary' /> Subagent
        </span>
        <span className='flex items-center gap-1'>
          <Icons.tools size={15} className='text-ink-4' /> Tool call
        </span>
        <span className='flex items-center gap-1'>
          <Icons.circleX size={15} className='text-danger' /> Stopped by error
        </span>
      </div>
    </div>
  );
}
