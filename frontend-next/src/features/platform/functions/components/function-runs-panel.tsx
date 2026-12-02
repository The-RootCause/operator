'use client';

/**
 * Runs tab of a function — `GET …/functions/{id}/runs` (paged by `before`, polling while any run is
 * RUNNING). A row opens the run detail modal (`?run=<id>`, so a run is linkable).
 */
import * as React from 'react';
import Link from 'next/link';
import { useInfiniteQuery } from '@tanstack/react-query';
import { parseAsString, useQueryState } from 'nuqs';
import { Button, Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import {
  GridTable,
  relativeTime,
  type GridColumn
} from '@/features/platform/agents/components/list-primitives';
import { formatDateTime, formatMs } from '@/features/platform/conversations/lib/format';
import { getErrorMessage } from '@/lib/platform-api/errors';
import type { FunctionRunSummary } from '@/types/platform';
import { functionRunsInfiniteQueryOptions } from '../api/queries';
import { RunDetailModal, RunStatusPill, triggerLabel } from './run-view';

export function useRunParam() {
  return useQueryState('run', parseAsString);
}

export function RunsGrid({
  runs,
  onOpen,
  conversationHref,
  showFunction = false,
  empty
}: {
  runs: FunctionRunSummary[];
  onOpen: (runId: string) => void;
  conversationHref?: (conversationId: string) => string;
  showFunction?: boolean;
  empty: React.ReactNode;
}) {
  const columns: GridColumn<FunctionRunSummary>[] = [
    {
      key: 'status',
      title: 'Run',
      track: '150px',
      render: (r) => (
        <button
          type='button'
          onClick={() => onOpen(r.id)}
          className='flex items-center gap-2 text-left'
          aria-label='Open run'
        >
          <RunStatusPill status={r.status} />
        </button>
      )
    },
    ...(showFunction
      ? [
          {
            key: 'fn',
            title: 'Function',
            track: 'minmax(140px,1fr)',
            render: (r: FunctionRunSummary) => (
              <span className='text-ink truncate font-mono text-xs'>{r.functionSlug}</span>
            )
          }
        ]
      : []),
    {
      key: 'trigger',
      title: 'Trigger',
      track: 'minmax(130px,1fr)',
      render: (r) => <span className='text-ink-2 truncate text-xs'>{triggerLabel(r.trigger)}</span>
    },
    {
      key: 'started',
      title: 'Started',
      track: '150px',
      render: (r) => (
        <span className='text-ink-3 text-xs whitespace-nowrap' title={formatDateTime(r.startedAt)}>
          {relativeTime(r.startedAt) ?? '—'}
        </span>
      )
    },
    {
      key: 'duration',
      title: <span className='block pr-5 text-right'>Duration</span>,
      track: '100px',
      render: (r) => (
        <span className='text-ink w-full pr-5 text-right font-mono text-xs'>
          {r.durationMs != null ? formatMs(r.durationMs) : '—'}
        </span>
      )
    },
    {
      key: 'detail',
      title: 'Detail',
      track: 'minmax(160px,1.4fr)',
      render: (r) =>
        r.error ? (
          <span className='text-danger-text truncate text-xs' title={r.error}>
            {r.error}
          </span>
        ) : r.conversationId && conversationHref ? (
          <Link
            href={conversationHref(r.conversationId)}
            className='text-primary truncate text-xs hover:underline'
          >
            conv_{r.conversationId.slice(0, 8)}
          </Link>
        ) : (
          <span className='text-ink-5 text-xs'>
            {r.conversationId ? `conv_${r.conversationId.slice(0, 8)}` : 'No transcript'}
          </span>
        )
    },
    {
      key: 'open',
      track: '44px',
      render: (r) => (
        <button
          type='button'
          aria-label='Open run'
          onClick={() => onOpen(r.id)}
          className='text-ink-4 hover:bg-hover-wash hover:text-ink rounded-nav flex size-7 items-center justify-center'
        >
          <Icons.chevronRight size={18} />
        </button>
      )
    }
  ];
  return (
    <GridTable
      columns={columns}
      rows={runs}
      rowKey={(r) => r.id}
      minWidth={showFunction ? 820 : 720}
      empty={empty}
    />
  );
}

export function FunctionRunsPanel({
  envId,
  functionId,
  conversationHref
}: {
  envId: string;
  functionId: string;
  conversationHref: (conversationId: string) => string;
}) {
  const query = useInfiniteQuery(functionRunsInfiniteQueryOptions(envId, functionId));
  const [runId, setRunId] = useRunParam();
  const runs = React.useMemo(() => query.data?.pages.flat() ?? [], [query.data]);

  if (query.isLoading) return <Skeleton active paragraph={{ rows: 5 }} />;
  if (query.error)
    return (
      <div className='text-danger-text text-body'>
        {getErrorMessage(query.error, "Couldn't load runs.")}
      </div>
    );

  return (
    <div className='flex flex-col gap-3'>
      <RunsGrid
        runs={runs}
        onOpen={(id) => void setRunId(id)}
        conversationHref={conversationHref}
        empty={
          <div className='text-ink-4 flex flex-col items-center gap-1 px-5 py-10 text-body'>
            <span className='text-ink font-medium'>No runs yet</span>
            Runs appear here when a trigger fires or someone runs this function on a conversation.
          </div>
        }
      />
      {query.hasNextPage && (
        <Button
          onClick={() => void query.fetchNextPage()}
          loading={query.isFetchingNextPage}
          className='self-center'
        >
          Load older runs
        </Button>
      )}
      <RunDetailModal runId={runId} onClose={() => void setRunId(null)} />
    </div>
  );
}
