'use client';

import * as React from 'react';
import Link from 'next/link';
import { useQuery } from '@tanstack/react-query';
import { Alert, Skeleton } from 'antd';
import { format } from 'date-fns';
import { Icons } from '@/components/icons';
import { Eyebrow } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { toolCallHistoryQueryOptions } from '@/features/platform/tool-call-history/api/queries';
import type { ToolCallHistoryEntry } from '@/features/platform/tool-call-history/api/types';

export type RunsWindow = '24h' | '7d';

const WINDOW_MS: Record<RunsWindow, number> = { '24h': 24 * 3600_000, '7d': 7 * 24 * 3600_000 };
const BUCKETS: Record<RunsWindow, number> = { '24h': 24, '7d': 28 };

/** Query options for this tool's runs in a window — shared by the editor's tab count and this panel. */
export function toolRunsQueryOptions(envId: string, slug: string, since: string) {
  return toolCallHistoryQueryOptions(envId, { toolName: slug, from: since, limit: 1000 });
}

function percentile(sorted: number[], p: number): number | null {
  if (sorted.length === 0) return null;
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return sorted[idx];
}

function fmtMs(ms: number | null): string {
  if (ms === null) return '—';
  return ms >= 1000 ? `${(ms / 1000).toFixed(1)} s` : `${Math.round(ms)} ms`;
}

function compactJson(value: unknown): string {
  if (value === undefined) return '';
  if (value !== null && typeof value === 'object' && !Array.isArray(value)) {
    return Object.entries(value as Record<string, unknown>)
      .map(([k, v]) => `${k} ${JSON.stringify(v)}`)
      .join('  ');
  }
  return JSON.stringify(value);
}

/**
 * Tool "Runs" tab (2026-11 redesign). This tool's real call history from
 * `GET .../tool-call-history?toolName=<slug>&from=<window start>&limit=1000` (exact slug match,
 * server-side). Everything shown is derived from those rows: call count, success rate, p50/p95
 * latency, a per-bucket OK/failed bar chart, the runs table, and a detail panel for the selected
 * run (its stored arguments + result JSON, latency, conversation deep link).
 *
 * Not in the API, so not shown: per-attempt retry timelines and the resolved outbound HTTP request
 * (the history row stores only the tool's arguments/result), and a "Re-run" action. Only DIRECT
 * agent calls are recorded (never a delegated subagent's own tool calls — documented backend
 * limitation), and 1000 rows is the server's hard cap.
 */
export function ToolRunsPanel({
  envId,
  orgId,
  projectId,
  slug,
  since,
  window
}: {
  envId: string;
  orgId: string;
  projectId: string;
  slug: string;
  since: string;
  window: RunsWindow;
}) {
  const query = useQuery(toolRunsQueryOptions(envId, slug, since));
  const runs = React.useMemo(
    () => (query.data ?? []).toSorted((a, b) => b.startedAt.localeCompare(a.startedAt)),
    [query.data]
  );
  const [selectedId, setSelectedId] = React.useState<string | null>(null);
  const selected = runs.find((r) => r.traceId === selectedId) ?? runs[0] ?? null;
  const conversationHref = (id: string) => `/orgs/${orgId}/projects/${projectId}/env/${envId}/conversations/${id}`;

  if (query.isLoading) return <Skeleton active paragraph={{ rows: 8 }} />;
  if (query.isError) return <Alert type='error' showIcon message="Couldn't load this tool's call history." />;

  const total = runs.length;
  const ok = runs.filter((r) => r.success).length;
  const latencies = runs.map((r) => r.latencyMs).toSorted((a, b) => a - b);
  const p50 = percentile(latencies, 50);
  const p95 = percentile(latencies, 95);

  // Bucketed OK/failed counts across the window.
  const bucketCount = BUCKETS[window];
  const start = new Date(since).getTime();
  const span = WINDOW_MS[window];
  const buckets = Array.from({ length: bucketCount }, () => ({ ok: 0, failed: 0 }));
  for (const r of runs) {
    const i = Math.floor(((new Date(r.startedAt).getTime() - start) / span) * bucketCount);
    if (i >= 0 && i < bucketCount) buckets[i][r.success ? 'ok' : 'failed'] += 1;
  }
  const maxBucket = Math.max(1, ...buckets.map((b) => b.ok + b.failed));
  const axisLabels = [0, 0.25, 0.5, 0.75].map((f) =>
    format(new Date(start + f * span), window === '24h' ? 'HH:mm' : 'EEE d')
  );

  return (
    // Bleeds to the page edges like the Request tab: padded left column, a full-height
    // 380px white detail rail on the right.
    <div className='-mx-4 -mt-6 -mb-8 grid min-h-[calc(100vh-170px)] grid-cols-1 md:-mx-8 xl:grid-cols-[minmax(0,1fr)_380px]'>
      <div className='flex min-w-0 flex-col gap-4 px-4 py-6 md:px-8'>
        <div className='bg-card border-border flex flex-col gap-3.5 rounded-card border px-5 py-[18px]'>
          <div className='flex flex-wrap items-end gap-8'>
            <Stat label='Calls' value={total.toLocaleString()} />
            <Stat
              label='Success'
              value={total ? `${((ok / total) * 100).toFixed(1)}%` : '—'}
              className={total ? 'text-success' : undefined}
            />
            <Stat
              label='p50 · p95'
              value={
                <>
                  {fmtMs(p50)}
                  <span className='text-ink-4 text-title font-medium'> · {fmtMs(p95)}</span>
                </>
              }
            />
            <div className='text-ink-3 ml-auto flex items-center gap-3 text-xs'>
              <span className='inline-flex items-center gap-[5px]'>
                <span className='bg-primary size-2 rounded-2xs' />
                OK
              </span>
              <span className='inline-flex items-center gap-[5px]'>
                <span className='bg-destructive size-2 rounded-2xs' />
                Failed
              </span>
            </div>
          </div>
          <div className='border-surface-sunken flex h-[90px] items-end gap-1 border-b'>
            {buckets.map((b, i) => {
              const n = b.ok + b.failed;
              const h = (n / maxBucket) * 100;
              const tone = n === 0 ? 'bg-surface-sunken' : h > 55 ? 'bg-primary' : h > 35 ? 'bg-primary/50' : 'bg-primary-border';
              return (
                <div key={i} className='flex h-full flex-1 flex-col justify-end' title={`${b.ok} ok · ${b.failed} failed`}>
                  <div className='flex flex-col overflow-hidden rounded-t-xs' style={{ height: `${Math.max(h, 3)}%` }}>
                    {b.failed > 0 && <div className='bg-destructive' style={{ flex: b.failed }} />}
                    <div className={tone} style={{ flex: b.ok || (b.failed ? 0 : 1) }} />
                  </div>
                </div>
              );
            })}
          </div>
          <div className='text-ink-5 flex justify-between font-mono text-caption'>
            {axisLabels.map((l) => (
              <span key={l}>{l}</span>
            ))}
            <span>now</span>
          </div>
        </div>

        <div className='bg-card border-border relative flex-1 overflow-x-auto rounded-card border'>
          <div className='grid min-w-[680px] grid-cols-[36px_1.3fr_1fr_1.4fr_130px_80px] items-center text-body'>
            {['', 'Arguments', 'Agent', 'Conversation', 'Latency', 'When'].map((h, i) => (
              <div
                key={i}
                className='bg-surface-subtle text-ink-5 self-stretch py-[11px] text-caption font-medium tracking-eyebrow uppercase'
              >
                {h}
              </div>
            ))}
            {runs.slice(0, 200).map((r) => (
              <RunRow
                key={r.traceId}
                run={r}
                active={selected?.traceId === r.traceId}
                onSelect={() => setSelectedId(r.traceId)}
                conversationHref={conversationHref(r.conversationId)}
              />
            ))}
          </div>
          {runs.length === 0 && (
            <p className='text-ink-4 border-surface-sunken border-t px-5 py-10 text-center text-body'>
              No calls to <span className='font-mono'>{slug}</span> in this window.
            </p>
          )}
          {runs.length > 200 && (
            <p className='text-ink-4 px-5 py-3 text-xs'>Showing the latest 200 of {runs.length} calls.</p>
          )}
        </div>
      </div>

      <RunDetail run={selected} conversationHref={selected ? conversationHref(selected.conversationId) : null} />
    </div>
  );
}

function Stat({ label, value, className }: { label: string; value: React.ReactNode; className?: string }) {
  return (
    <div className='flex flex-col gap-0.5'>
      <div className='text-ink-4 text-xs'>{label}</div>
      <div className={cn('text-ink text-2xl font-semibold tracking-tight', className)}>{value}</div>
    </div>
  );
}

function RunRow({
  run,
  active,
  onSelect,
  conversationHref
}: {
  run: ToolCallHistoryEntry;
  active: boolean;
  onSelect: () => void;
  conversationHref: string;
}) {
  const cell = cn('border-surface-sunken flex h-full min-w-0 items-center border-t', active && 'bg-primary-softer');
  return (
    <div
      role='row'
      tabIndex={0}
      onClick={onSelect}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') onSelect();
      }}
      className='contents cursor-pointer'
    >
      <div className={cn(cell, 'py-3 pl-[18px]')}>
        {run.success ? (
          <Icons.circleCheck size={17} className='text-success shrink-0' />
        ) : (
          <Icons.xCircle size={17} className='text-destructive shrink-0' />
        )}
      </div>
      <div className={cn(cell, 'py-3')}>
        <span className='text-ink truncate font-mono text-xs'>{compactJson(run.arguments) || '—'}</span>
      </div>
      <div className={cn(cell, 'text-ink gap-1.5')}>
        <Icons.agents size={16} className='text-primary shrink-0' />
        <span className='truncate'>{run.agentName}</span>
      </div>
      <div className={cell}>
        <Link
          href={conversationHref}
          onClick={(e) => e.stopPropagation()}
          className='text-primary hover:text-primary-hover truncate font-mono text-xs hover:underline'
        >
          {run.conversationId.slice(0, 8)}
        </Link>
      </div>
      <div className={cn(cell, 'font-mono text-xs', run.success ? 'text-ink' : 'text-destructive')}>
        {fmtMs(run.latencyMs)}
      </div>
      <div className={cn(cell, 'text-ink-5 text-xs whitespace-nowrap')}>{format(new Date(run.startedAt), 'h:mm a')}</div>
    </div>
  );
}

function RunDetail({ run, conversationHref }: { run: ToolCallHistoryEntry | null; conversationHref: string | null }) {
  return (
    <aside className='bg-card border-border flex min-w-0 flex-col gap-3.5 border-l p-[22px]'>
      {!run ? (
        <p className='text-ink-4 text-body'>Select a run to see its arguments and result.</p>
      ) : (
        <>
          <div className='flex items-center gap-2.5'>
            {run.success ? (
              <Icons.circleCheck size={22} className='text-success' />
            ) : (
              <Icons.xCircle size={22} className='text-destructive' />
            )}
            <span className='text-ink flex-1 text-base font-semibold'>{run.success ? 'Succeeded' : 'Failed'}</span>
            <span className='text-ink-4 font-mono text-xs'>{fmtMs(run.latencyMs)}</span>
          </div>
          <p className='text-ink-2 text-body leading-[1.55]'>
            Called by {run.agentName} · {format(new Date(run.startedAt), 'MMM d, yyyy HH:mm:ss')}
          </p>
          <Eyebrow>Arguments</Eyebrow>
          <JsonBlock value={run.arguments} />
          <Eyebrow>Result</Eyebrow>
          <JsonBlock value={run.result} />
          {conversationHref && (
            <Link
              href={conversationHref}
              className='text-primary hover:text-primary-hover inline-flex items-center gap-1 text-body hover:underline'
            >
              <Icons.messages size={16} />
              Open conversation
            </Link>
          )}
        </>
      )}
    </aside>
  );
}

function JsonBlock({ value }: { value: unknown }) {
  const text = value === undefined || value === null ? 'null' : JSON.stringify(value, null, 2);
  return (
    <pre className='bg-inverse text-inverse-foreground m-0 max-h-[260px] overflow-auto rounded-input p-3 font-mono text-label leading-[1.7] whitespace-pre-wrap break-words'>
      {text}
    </pre>
  );
}
