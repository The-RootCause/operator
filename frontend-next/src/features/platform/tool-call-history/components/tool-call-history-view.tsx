'use client';

// Tool calls (2026-11 redesign) — read-only, env-scoped history of every DIRECT tool
// call an agent made (`GET /api/v1/environments/{envId}/tool-call-history`, see `../api/service.ts`
// for why it's cast through `as any`, and for the documented gap that a delegated subagent's own
// tool calls never appear here).
//
// Full-bleed two-pane layout (no `PageContainer`): the main column has the page title, three stat
// tiles computed from the LOADED rows (count, success rate, median latency — honest over whatever
// the current filters returned, capped by the server's default 200-row limit, which the tile hints
// when hit), a filter row, and a framed antd table (Tool · arguments | Agent | Latency bar | When).
// Clicking a row opens it in the right-hand detail pane: status, conversation link, caller,
// latency, the arguments it was called with, and the raw response on a dark code panel.
//
// Filters: agent / tool / status / date range are nuqs URL state feeding the SAME server-side query
// params as before. Latency is client-side only (the backend has no latency param): a min/max range
// applied to the loaded rows, reset whenever the server-filtered dataset changes. The design's
// "Resolved request" (method/URL/headers) and HTTP status code aren't in the history DTO, so the
// detail pane shows the call's arguments and a success/failed pill instead.

import { PlatformTable } from '@/components/platform/platform-table';
import { ListPageHeader } from '@/features/platform/agents/components/page-header';
import { Eyebrow, IconTile } from '@/components/platform/ds';
import { Icons } from '@/components/icons';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { JsonDark, KeyValueLines } from '@/features/platform/conversations/components/conversation-ui';
import { formatMs, formatWhen, inlineValue } from '@/features/platform/conversations/lib/format';
import { cn } from '@/lib/utils';
import { toolCallHistoryQueryOptions } from '../api/queries';
import type { ToolCallHistoryEntry, ToolCallHistoryFilters } from '../api/types';
import { useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { DatePicker, Popover, Select, Slider, type TableColumnsType } from 'antd';
import dayjs from 'dayjs';
import Link from 'next/link';
import { parseAsIsoDateTime, parseAsString, parseAsStringEnum, useQueryStates } from 'nuqs';
import * as React from 'react';

const { RangePicker } = DatePicker;

/** Server default page size — if exactly this many rows come back there are probably more. */
const SERVER_DEFAULT_LIMIT = 200;

function argsPreview(args: unknown): string {
  if (args && typeof args === 'object' && !Array.isArray(args)) {
    const entries = Object.entries(args as Record<string, unknown>);
    if (entries.length === 0) return '{}';
    return entries
      .slice(0, 2)
      .map(([k, v]) => `${k}: ${inlineValue(v, 28)}`)
      .join(', ') + (entries.length > 2 ? ', …' : '');
  }
  return inlineValue(args, 60);
}

function median(values: number[]): number | null {
  if (values.length === 0) return null;
  const sorted = values.toSorted((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
}

function MetricTile({
  icon,
  tone,
  label,
  value,
  hint
}: {
  icon: React.ReactNode;
  tone: 'primary' | 'success' | 'brand';
  label: React.ReactNode;
  value: React.ReactNode;
  hint?: React.ReactNode;
}) {
  return (
    <div className='bg-card border-border flex items-center gap-3.5 rounded-card border px-[18px] py-4'>
      <IconTile tone={tone} size={40}>
        {icon}
      </IconTile>
      <div className='flex min-w-0 flex-col gap-0.5'>
        <div className='text-ink-4 text-xs'>{label}</div>
        <div className='text-ink text-h3 leading-(--line-height-ui) font-semibold tracking-tight'>{value}</div>
        {hint && <div className='text-ink-5 text-label'>{hint}</div>}
      </div>
    </div>
  );
}

function DetailPane({
  entry,
  conversationHref,
  agentHref
}: {
  entry: ToolCallHistoryEntry | null;
  conversationHref: (id: string) => string;
  agentHref: (id: string) => string;
}) {
  if (!entry) {
    return (
      <aside className='bg-surface-subtle border-border text-ink-4 hidden w-[380px] shrink-0 flex-col items-center justify-center gap-2 border-l p-6 text-center text-body xl:flex'>
        <Icons.tools size={26} />
        Select a call to inspect its arguments and response.
      </aside>
    );
  }
  return (
    <aside className='bg-surface-subtle border-border hidden w-[380px] shrink-0 flex-col gap-3.5 overflow-y-auto border-l p-6 xl:flex'>
      <div className='flex items-center gap-2.5'>
        {entry.success ? (
          <Icons.circleCheck size={22} className='text-success' />
        ) : (
          <Icons.circleX size={22} className='text-danger' />
        )}
        <span className='text-ink flex-1 truncate text-lg font-semibold tracking-snug'>{entry.toolName}</span>
        <span
          className={cn(
            'rounded-full px-2 py-0.5 text-xs',
            entry.success ? 'bg-success-soft text-success-text' : 'bg-danger-soft text-danger-text'
          )}
        >
          {entry.success ? 'Success' : 'Failed'}
        </span>
      </div>
      <div className='grid grid-cols-[114px_1fr] items-center gap-y-2 text-meta'>
        <span className='text-ink-3 flex items-center gap-2'>
          <Icons.forum size={16} className='text-ink-4' /> Conversation
        </span>
        <Link href={conversationHref(entry.conversationId)} className='text-primary hover:text-primary-hover truncate'>
          Open conversation <span className='font-mono text-xs'>{entry.conversationId.slice(0, 8)}</span>
        </Link>
        <span className='text-ink-3 flex items-center gap-2'>
          <Icons.agents size={16} className='text-ink-4' /> Called by
        </span>
        <Link href={agentHref(entry.agentId)} className='text-ink hover:text-primary-text truncate'>
          {entry.agentName}
        </Link>
        <span className='text-ink-3 flex items-center gap-2'>
          <Icons.clock size={16} className='text-ink-4' /> Latency
        </span>
        <span className='text-ink'>{formatMs(entry.latencyMs)}</span>
        <span className='text-ink-3 flex items-center gap-2'>
          <Icons.calendar size={16} className='text-ink-4' /> Started
        </span>
        <span className='text-ink'>{new Date(entry.startedAt).toLocaleString()}</span>
      </div>
      <Eyebrow>Arguments</Eyebrow>
      <div className='bg-surface-sunken rounded-nav px-2.5 py-2'>
        <KeyValueLines value={entry.arguments} />
      </div>
      <Eyebrow>Response</Eyebrow>
      <JsonDark value={entry.result} className='min-h-[220px] flex-1 p-3.5 text-xs' />
    </aside>
  );
}

export function ToolCallHistoryView({
  orgId,
  projectId,
  envId
}: {
  orgId: string;
  projectId: string;
  envId: string;
}) {
  const [params, setParams] = useQueryStates({
    agentId: parseAsString,
    toolName: parseAsString,
    success: parseAsStringEnum(['true', 'false']),
    from: parseAsIsoDateTime,
    to: parseAsIsoDateTime
  });

  const { data: agents } = useQuery(agentsQueryOptions(envId));

  const filters: ToolCallHistoryFilters = {
    ...(params.agentId && { agentId: params.agentId }),
    ...(params.toolName && { toolName: params.toolName }),
    ...(params.success && { success: params.success === 'true' }),
    ...(params.from && { from: params.from.toISOString() }),
    ...(params.to && { to: params.to.toISOString() })
  };

  const { data: entries } = useSuspenseQuery(toolCallHistoryQueryOptions(envId, filters));

  const envBase = `/orgs/${orgId}/projects/${projectId}/env/${envId}`;

  const latencyBounds = React.useMemo<[number, number]>(() => {
    if (entries.length === 0) return [0, 0];
    let lo = Infinity;
    let hi = -Infinity;
    for (const e of entries) {
      lo = Math.min(lo, e.latencyMs);
      hi = Math.max(hi, e.latencyMs);
    }
    return [lo, hi];
  }, [entries]);

  // Client-only latency range; reset whenever the server-filtered dataset itself changes so a range
  // picked against a previous selection can't silently hide every row of a new result.
  // Keyed to the `entries` array it was picked against, so a new server result drops it (derived, no effect).
  const [latencyPick, setLatencyPick] = React.useState<{ data: ToolCallHistoryEntry[]; range: [number, number] } | null>(
    null
  );
  const latencyRange = latencyPick && latencyPick.data === entries ? latencyPick.range : null;
  const setLatencyRange = (range: [number, number] | null) =>
    setLatencyPick(range ? { data: entries, range } : null);

  const rows = React.useMemo(
    () =>
      latencyRange
        ? entries.filter((e) => e.latencyMs >= latencyRange[0] && e.latencyMs <= latencyRange[1])
        : entries,
    [entries, latencyRange]
  );
  const hasActiveFilters = Object.keys(filters).length > 0 || latencyRange !== null;

  const [selectedId, setSelectedId] = React.useState<string | null>(null);
  const selected = rows.find((e) => e.traceId === selectedId) ?? rows[0] ?? null;

  const successRate = rows.length ? (rows.filter((e) => e.success).length / rows.length) * 100 : null;
  const med = median(rows.map((e) => e.latencyMs));
  const maxLatency = Math.max(1, ...rows.map((e) => e.latencyMs));

  const toolOptions = React.useMemo(() => {
    const counts = new Map<string, number>();
    for (const e of entries) counts.set(e.toolName, (counts.get(e.toolName) ?? 0) + 1);
    if (params.toolName && !counts.has(params.toolName)) counts.set(params.toolName, 0);
    return Array.from(counts.entries())
      .toSorted((a, b) => a[0].localeCompare(b[0]))
      .map(([value, count]) => ({ value, label: `${value} (${count})` }));
  }, [entries, params.toolName]);

  const agentRoot = (agents ?? []).find((a) => !a.parentAgentId)?.id;

  const columns: TableColumnsType<ToolCallHistoryEntry> = [
    {
      key: 'tool',
      title: 'Tool · arguments',
      onHeaderCell: () => ({ style: { whiteSpace: 'nowrap' } }),
      render: (_, e) => (
        <div className='flex items-start gap-2.5'>
          {e.success ? (
            <Icons.circleCheck size={18} className='text-success mt-px shrink-0' />
          ) : (
            <Icons.circleX size={18} className='text-danger mt-px shrink-0' />
          )}
          <div className='min-w-0'>
            <div className='text-ink font-mono text-body font-medium'>{e.toolName}</div>
            <div className={cn('truncate font-mono text-label', e.success ? 'text-ink-4' : 'text-danger-text')}>
              {e.success ? argsPreview(e.arguments) : `Failed · ${argsPreview(e.arguments)}`}
            </div>
          </div>
        </div>
      )
    },
    {
      key: 'agent',
      title: 'Agent',
      width: 190,
      render: (_, e) => (
        <span className='text-ink flex items-center gap-2'>
          {e.agentId === agentRoot ? (
            <Icons.xray size={16} className='text-brand' />
          ) : (
            <Icons.agents size={16} className='text-primary' />
          )}
          <span className='truncate'>{e.agentName}</span>
        </span>
      )
    },
    {
      key: 'latency',
      title: 'Latency',
      width: 200,
      sorter: (a, b) => a.latencyMs - b.latencyMs,
      render: (_, e) => (
        <span className='flex items-center gap-2.5'>
          <span className='bg-sidebar relative h-1.5 w-[110px] overflow-hidden rounded-full'>
            <span
              className={cn('absolute inset-y-0 left-0 rounded-full', e.success ? 'bg-primary' : 'bg-danger')}
              style={{ width: `${Math.max(3, (e.latencyMs / maxLatency) * 100)}%` }}
            />
          </span>
          <span className='font-mono text-xs whitespace-nowrap'>{formatMs(e.latencyMs)}</span>
        </span>
      )
    },
    {
      key: 'when',
      title: 'When',
      dataIndex: 'startedAt',
      width: 120,
      defaultSortOrder: 'descend',
      sorter: (a, b) => new Date(a.startedAt).getTime() - new Date(b.startedAt).getTime(),
      render: (v: string) => (
        <span className='text-ink-4 text-meta whitespace-nowrap' title={new Date(v).toLocaleString()}>
          {formatWhen(v)}
        </span>
      )
    }
  ];

  const latencyFilter = (
    <div className='flex w-[260px] flex-col gap-2'>
      <div className='text-ink-3 text-xs'>
        {formatMs((latencyRange ?? latencyBounds)[0])} – {formatMs((latencyRange ?? latencyBounds)[1])}
      </div>
      <Slider
        range
        min={latencyBounds[0]}
        max={Math.max(latencyBounds[1], latencyBounds[0] + 1)}
        value={latencyRange ?? latencyBounds}
        onChange={(v) => setLatencyRange(v as [number, number])}
      />
      {latencyRange && (
        <button type='button' className='text-primary self-start text-xs' onClick={() => setLatencyRange(null)}>
          Reset
        </button>
      )}
    </div>
  );

  return (
    <div className='flex min-h-0 flex-1'>
      <div className='flex min-w-0 flex-1 flex-col gap-5 overflow-y-auto px-4 pt-6 pb-8 md:px-8 md:pt-7'>
        <ListPageHeader title='Tool calls' description='Every call an agent made to a tool on this branch.' />

        <div className='grid grid-cols-1 gap-4 md:grid-cols-3'>
          <MetricTile
            tone='primary'
            icon={<Icons.bolt size={22} />}
            label='Calls'
            value={rows.length.toLocaleString()}
            hint={entries.length >= SERVER_DEFAULT_LIMIT ? `Latest ${SERVER_DEFAULT_LIMIT} loaded` : hasActiveFilters ? 'Matching filters' : undefined}
          />
          <MetricTile
            tone='success'
            icon={<Icons.taskAlt size={22} />}
            label='Success rate'
            value={successRate === null ? '—' : `${successRate.toFixed(successRate === 100 || successRate === 0 ? 0 : 1)}%`}
          />
          <MetricTile
            tone='brand'
            icon={<Icons.timer size={22} />}
            label='Median latency'
            value={med === null ? '—' : formatMs(med)}
          />
        </div>

        <div className='flex flex-wrap items-center gap-2'>
          <Select
            allowClear
            placeholder={
              <span className='flex items-center gap-1.5'>
                <Icons.agents size={14} /> Agent
              </span>
            }
            value={params.agentId ?? undefined}
            onChange={(v?: string) => void setParams({ agentId: v ?? null })}
            options={(agents ?? []).map((a) => ({ value: a.id, label: a.name }))}
            style={{ minWidth: 150 }}
            popupMatchSelectWidth={false}
          />
          <Select
            allowClear
            placeholder={
              <span className='flex items-center gap-1.5'>
                <Icons.tools size={14} /> Tool
              </span>
            }
            value={params.toolName ?? undefined}
            onChange={(v?: string) => void setParams({ toolName: v ?? null })}
            options={toolOptions}
            style={{ minWidth: 140 }}
            popupMatchSelectWidth={false}
          />
          <Select
            allowClear
            placeholder={
              <span className='flex items-center gap-1.5'>
                <Icons.circleCheck size={14} /> Status
              </span>
            }
            value={params.success ?? undefined}
            onChange={(v?: string) => void setParams({ success: v === 'true' || v === 'false' ? v : null })}
            options={[
              { value: 'true', label: 'Success' },
              { value: 'false', label: 'Failed' }
            ]}
            style={{ minWidth: 120 }}
          />
          <Popover content={latencyFilter} trigger='click' placement='bottomLeft'>
            <button
              type='button'
              disabled={entries.length === 0}
              className={cn(
                'inline-flex h-[34px] items-center gap-1.5 rounded-button border px-3 text-body disabled:opacity-50',
                latencyRange
                  ? 'bg-primary-softer border-primary-border text-primary-text'
                  : 'bg-card border-border text-ink-2 hover:border-border-strong'
              )}
            >
              <Icons.clock size={15} />
              {latencyRange ? `${formatMs(latencyRange[0])} – ${formatMs(latencyRange[1])}` : 'Latency'}
            </button>
          </Popover>
          <Popover
            trigger='click'
            placement='bottomLeft'
            content={
              <RangePicker
                showTime
                style={{ width: 300 }}
                value={params.from && params.to ? [dayjs(params.from), dayjs(params.to)] : null}
                onChange={(dates) => {
                  if (!dates || !dates[0] || !dates[1]) {
                    void setParams({ from: null, to: null });
                    return;
                  }
                  void setParams({ from: dates[0].toDate(), to: dates[1].toDate() });
                }}
              />
            }
          >
            <button
              type='button'
              className={cn(
                'inline-flex h-[34px] items-center gap-1.5 rounded-button border px-3 text-body',
                params.from
                  ? 'bg-primary-softer border-primary-border text-primary-text'
                  : 'bg-card border-border text-ink-2 hover:border-border-strong'
              )}
            >
              <Icons.calendar size={15} />
              {params.from && params.to
                ? `${dayjs(params.from).format('MMM D, HH:mm')} – ${dayjs(params.to).format('MMM D, HH:mm')}`
                : 'Any time'}
            </button>
          </Popover>
        </div>

        <PlatformTable<ToolCallHistoryEntry>
          framed
          rowKey='traceId'
          columns={columns}
          dataSource={rows}
          hasActiveFilters={hasActiveFilters}
          pagination={{ pageSize: 20, showSizeChanger: false, hideOnSinglePage: true }}
          rowClassName={(e) => (selected && e.traceId === selected.traceId ? '[&>td]:!bg-brand-soft' : '')}
          onRow={(e) => ({ onClick: () => setSelectedId(e.traceId), style: { cursor: 'pointer' } })}
          emptyState={{
            title: 'No tool calls yet',
            description: 'Tool calls made by agents in this environment will show up here.'
          }}
          filteredEmptyState={{
            title: 'No calls match your filters',
            description: 'Try a different agent, tool, status, latency, or date range.'
          }}
        />
      </div>
      <DetailPane
        entry={selected}
        conversationHref={(id) => `${envBase}/conversations/${id}`}
        agentHref={(id) => `${envBase}/agents/${id}`}
      />
    </div>
  );
}
