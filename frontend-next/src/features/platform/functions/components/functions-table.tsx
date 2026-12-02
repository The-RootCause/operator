'use client';

/**
 * Functions list (`GET …/environments/{envId}/functions`): name + slug + description, trigger chips
 * ("Manual only" when none), step count, last run (status + relative time), sync status, row menu.
 * Client-side search (`?q=`), same `GridTable` frame as the tools list.
 */
import * as React from 'react';
import Link from 'next/link';
import { useSuspenseQuery } from '@tanstack/react-query';
import { parseAsString, useQueryState } from 'nuqs';
import { Dropdown } from 'antd';
import type { MenuProps } from 'antd';
import { Icons } from '@/components/icons';
import { IconTile, Mono } from '@/components/platform/ds';
import { useDebounce } from '@/hooks/use-debounce';
import {
  GridTable,
  ListSearch,
  relativeTime,
  SyncStatusPill,
  type GridColumn
} from '@/features/platform/agents/components/list-primitives';
import { PRIMARY_LINK_BUTTON } from '@/features/platform/agents/components/page-header';
import type { FunctionSummary, FunctionTriggerType } from '@/types/platform';
import { functionsQueryOptions } from '../api/queries';
import { TRIGGER_LABEL } from '../lib/definition';
import { RunStatusPill } from './run-view';

export function FunctionTile({ size = 32 }: { size?: number }) {
  return (
    <IconTile tone='brand' size={size}>
      <Icons.functions size={Math.round(size * 0.56)} />
    </IconTile>
  );
}

export function TriggerChip({ trigger }: { trigger: string }) {
  return (
    <span className='bg-surface-sunken text-ink-2 rounded-tag inline-flex items-center gap-1 px-1.5 py-0.5 text-caption whitespace-nowrap'>
      <Icons.bolt size={12} className='text-ink-4' />
      {TRIGGER_LABEL[trigger as FunctionTriggerType] ?? trigger}
    </span>
  );
}

export function FunctionsTable({
  orgId,
  projectId,
  envId
}: {
  orgId: string;
  projectId: string;
  envId: string;
}) {
  const { data: functions } = useSuspenseQuery(functionsQueryOptions(envId));
  const base = `/orgs/${orgId}/projects/${projectId}/env/${envId}/functions`;
  const [search, setSearch] = useQueryState('q', parseAsString.withDefault(''));
  const q = useDebounce(search, 250).trim().toLowerCase();

  const filtered = functions.filter(
    (f) =>
      !q ||
      f.slug.toLowerCase().includes(q) ||
      (f.name ?? '').toLowerCase().includes(q) ||
      (f.description ?? '').toLowerCase().includes(q)
  );

  const columns: GridColumn<FunctionSummary>[] = [
    {
      key: 'fn',
      title: 'Function',
      track: 'minmax(240px,1.8fr)',
      render: (f) => (
        <Link href={`${base}/${f.id}`} className='group flex min-w-0 items-center gap-3'>
          <FunctionTile />
          <span className='flex min-w-0 flex-col gap-0.5'>
            <span className='flex min-w-0 items-baseline gap-2'>
              <span className='text-ink truncate font-medium underline-offset-2 group-hover:underline'>
                {f.name || f.slug}
              </span>
              {f.name && <Mono className='text-ink-4 truncate'>{f.slug}</Mono>}
            </span>
            <span className='text-ink-4 truncate text-xs' title={f.description ?? undefined}>
              {f.description || '—'}
            </span>
          </span>
        </Link>
      )
    },
    {
      key: 'triggers',
      title: 'Triggers',
      track: 'minmax(170px,1.2fr)',
      render: (f) =>
        f.triggers.length === 0 ? (
          <span className='text-ink-5 text-xs'>Manual only</span>
        ) : (
          <span className='flex flex-wrap gap-1 py-2'>
            {f.triggers.map((t) => (
              <TriggerChip key={t} trigger={t} />
            ))}
          </span>
        )
    },
    {
      key: 'steps',
      title: <span className='block pr-6 text-right'>Steps</span>,
      track: '80px',
      render: (f) => (
        <span className='text-ink w-full pr-6 text-right font-mono text-xs'>{f.stepCount}</span>
      )
    },
    {
      key: 'last',
      title: 'Last run',
      track: '170px',
      render: (f) =>
        f.lastRun ? (
          <Link
            href={`${base}/${f.id}?tab=runs&run=${f.lastRun.id}`}
            className='flex items-center gap-2'
          >
            <RunStatusPill status={f.lastRun.status} />
            <span className='text-ink-4 text-xs whitespace-nowrap' title={f.lastRun.startedAt}>
              {relativeTime(f.lastRun.startedAt)}
            </span>
          </Link>
        ) : (
          <span className='text-ink-5 text-xs'>Never run</span>
        )
    },
    {
      key: 'status',
      title: 'Status',
      track: '120px',
      render: (f) => <SyncStatusPill status={f.syncStatus} />
    },
    { key: 'actions', track: '40px', render: (f) => <FunctionRowMenu href={`${base}/${f.id}`} /> }
  ];

  if (functions.length === 0) return <FunctionsEmptyState newHref={`${base}/new`} />;

  return (
    <>
      <div className='flex flex-wrap items-center gap-2'>
        <ListSearch
          value={search}
          onChange={(v) => void setSearch(v || null)}
          placeholder='Search functions'
        />
      </div>
      <GridTable<FunctionSummary>
        columns={columns}
        rows={filtered}
        rowKey={(f) => f.id}
        minWidth={820}
        empty={
          <div className='text-ink-4 flex flex-col items-center gap-1 px-5 py-10 text-body'>
            <span className='text-ink font-medium'>No functions match “{search}”</span>
            Try a different search.
          </div>
        }
      />
    </>
  );
}

function FunctionsEmptyState({ newHref }: { newHref: string }) {
  const points = [
    {
      icon: <Icons.bolt size={17} />,
      text: 'Run automatically when a transcript ends, times out or a handoff ends — or on demand.'
    },
    {
      icon: <Icons.sparkles size={17} />,
      text: 'Call a model with structured JSON output, branch on the result, transform data.'
    },
    {
      icon: <Icons.dataObject size={17} />,
      text: 'Write back to transcript state, call a tool or a webhook, return a result.'
    }
  ];
  return (
    <div className='bg-card border-border flex flex-col items-center gap-5 rounded-card border px-5 py-12 text-center'>
      <FunctionTile size={48} />
      <div className='flex max-w-[520px] flex-col gap-1.5'>
        <h3 className='text-ink text-title font-semibold'>No functions yet</h3>
        <p className='text-ink-3 text-body'>
          A function is a small, fixed pipeline of steps — not an agent: no chat, no memory, no tool
          loop. Every step and its output is recorded, so each run is auditable.
        </p>
      </div>
      <ul className='flex max-w-[560px] flex-col gap-2 text-left'>
        {points.map((p) => (
          <li key={p.text} className='text-ink-2 flex items-start gap-2.5 text-body'>
            <span className='text-primary mt-0.5 shrink-0'>{p.icon}</span>
            {p.text}
          </li>
        ))}
      </ul>
      <Link href={newHref} className={PRIMARY_LINK_BUTTON}>
        <Icons.add size={17} />
        New function
      </Link>
    </div>
  );
}

function FunctionRowMenu({ href }: { href: string }) {
  const items: MenuProps['items'] = [
    { key: 'edit', icon: <Icons.edit size={14} />, label: <Link href={href}>Edit</Link> },
    {
      key: 'runs',
      icon: <Icons.history size={14} />,
      label: <Link href={`${href}?tab=runs`}>Runs</Link>
    }
  ];
  return (
    <Dropdown menu={{ items }} trigger={['click']} placement='bottomRight'>
      <span>
        <button
          type='button'
          aria-label='Open menu'
          title='Open menu'
          className='text-ink-4 hover:bg-hover-wash hover:text-ink rounded-nav flex size-7 items-center justify-center transition-colors'
        >
          <Icons.dots size={18} />
        </button>
      </span>
    </Dropdown>
  );
}
