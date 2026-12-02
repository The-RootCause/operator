'use client';

/**
 * Skills list (`GET …/environments/{envId}/skills`): name + slug + description, allowed-tools chips,
 * reference count, sync status (with the pending pull request, when there is one), row menu.
 * Client-side search (`?q=`), same `GridTable` frame as the functions list. A 404 means this
 * backend has no skills library: an explanatory notice instead of the table, and `SkillsPageActions`
 * hides "New skill".
 */
import * as React from 'react';
import Link from 'next/link';
import { useQuery } from '@tanstack/react-query';
import { parseAsString, useQueryState } from 'nuqs';
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { Callout, IconTile, Mono } from '@/components/platform/ds';
import { useDebounce } from '@/hooks/use-debounce';
import { getErrorMessage } from '@/lib/platform-api/errors';
import {
  GridTable,
  ListSearch,
  SyncStatusPill,
  type GridColumn
} from '@/features/platform/agents/components/list-primitives';
import { PRIMARY_LINK_BUTTON } from '@/features/platform/agents/components/page-header';
import { skillsQueryOptions } from '../api/queries';
import { isSkillsUnavailableError, type SkillSummary } from '../api/service';

export function SkillTile({ size = 32 }: { size?: number }) {
  return (
    <IconTile tone='primary' size={size}>
      <Icons.skills size={Math.round(size * 0.56)} />
    </IconTile>
  );
}

export function ToolNameChip({ name, missing = false }: { name: string; missing?: boolean }) {
  return (
    <span
      className={
        missing
          ? 'bg-warning-soft text-warning-text rounded-tag inline-flex items-center gap-1 px-1.5 py-0.5 font-mono text-caption whitespace-nowrap'
          : 'bg-surface-sunken text-ink-2 rounded-tag inline-flex items-center gap-1 px-1.5 py-0.5 font-mono text-caption whitespace-nowrap'
      }
    >
      <Icons.toolsCrossed size={12} className={missing ? undefined : 'text-ink-4'} />
      {name}
    </span>
  );
}

/** "New skill" — only once the library answered (hidden while loading and when it's unavailable). */
export function SkillsPageActions({ envId, newHref }: { envId: string; newHref: string }) {
  const { isSuccess } = useQuery(skillsQueryOptions(envId));
  if (!isSuccess) return null;
  return (
    <Link href={newHref} className={PRIMARY_LINK_BUTTON}>
      <Icons.add size={17} />
      New skill
    </Link>
  );
}

export function SkillsTable({
  orgId,
  projectId,
  envId
}: {
  orgId: string;
  projectId: string;
  envId: string;
}) {
  const query = useQuery(skillsQueryOptions(envId));
  const base = `/orgs/${orgId}/projects/${projectId}/env/${envId}/skills`;
  const [search, setSearch] = useQueryState('q', parseAsString.withDefault(''));
  const q = useDebounce(search, 250).trim().toLowerCase();

  if (query.isLoading) return <Skeleton active paragraph={{ rows: 4 }} />;
  if (query.error) {
    if (isSkillsUnavailableError(query.error)) return <SkillsUnavailable />;
    return (
      <Callout tone='danger' icon={<Icons.alertCircle size={16} />}>
        {getErrorMessage(query.error, "Couldn't load the skills.")}
      </Callout>
    );
  }
  const skills = query.data ?? [];
  if (skills.length === 0) return <SkillsEmptyState newHref={`${base}/new`} />;

  const filtered = skills.filter(
    (s) =>
      !q ||
      s.slug.toLowerCase().includes(q) ||
      (s.name ?? '').toLowerCase().includes(q) ||
      (s.description ?? '').toLowerCase().includes(q) ||
      s.allowedTools.some((t) => t.toLowerCase().includes(q))
  );

  const columns: GridColumn<SkillSummary>[] = [
    {
      key: 'skill',
      title: 'Skill',
      track: 'minmax(260px,2fr)',
      render: (s) => (
        <Link href={`${base}/${s.id}`} className='group flex min-w-0 items-center gap-3'>
          <SkillTile />
          <span className='flex min-w-0 flex-col gap-0.5'>
            <span className='flex min-w-0 items-baseline gap-2'>
              <span className='text-ink truncate font-medium underline-offset-2 group-hover:underline'>
                {s.name || s.slug}
              </span>
              {s.name && <Mono className='text-ink-4 truncate'>{s.slug}</Mono>}
            </span>
            <span className='text-ink-4 truncate text-xs' title={s.description || undefined}>
              {s.description || '—'}
            </span>
          </span>
        </Link>
      )
    },
    {
      key: 'tools',
      title: 'Allowed tools',
      track: 'minmax(180px,1.3fr)',
      render: (s) =>
        s.allowedTools.length === 0 ? (
          <span className='text-ink-5 text-xs'>Any granted tool</span>
        ) : (
          <span className='flex flex-wrap gap-1 py-2'>
            {s.allowedTools.map((t) => (
              <ToolNameChip key={t} name={t} />
            ))}
          </span>
        )
    },
    {
      key: 'refs',
      title: <span className='block pr-6 text-right'>References</span>,
      track: '110px',
      render: (s) => (
        <span
          className='text-ink w-full pr-6 text-right font-mono text-xs'
          title={s.referenceNames.join(', ') || undefined}
        >
          {s.referenceNames.length}
        </span>
      )
    },
    {
      key: 'status',
      title: 'Status',
      track: '170px',
      render: (s) => (
        <span className='flex flex-wrap items-center gap-2'>
          <SyncStatusPill status={s.syncStatus} />
          {s.pendingPrUrl && (
            <a
              href={s.pendingPrUrl}
              target='_blank'
              rel='noreferrer'
              className='text-primary inline-flex items-center gap-0.5 text-xs font-medium'
            >
              Pull request
              <Icons.externalLink size={12} />
            </a>
          )}
        </span>
      )
    },
    {
      key: 'actions',
      track: '40px',
      render: (s) => (
        <Link
          href={`${base}/${s.id}`}
          aria-label={`Edit ${s.slug}`}
          title='Edit'
          className='text-ink-4 hover:bg-hover-wash hover:text-ink rounded-nav flex size-7 items-center justify-center transition-colors'
        >
          <Icons.edit size={16} />
        </Link>
      )
    }
  ];

  return (
    <>
      <div className='flex flex-wrap items-center gap-2'>
        <ListSearch
          value={search}
          onChange={(v) => void setSearch(v || null)}
          placeholder='Search skills'
        />
      </div>
      <GridTable<SkillSummary>
        columns={columns}
        rows={filtered}
        rowKey={(s) => s.id}
        minWidth={820}
        empty={
          <div className='text-ink-4 flex flex-col items-center gap-1 px-5 py-10 text-body'>
            <span className='text-ink font-medium'>No skills match “{search}”</span>
            Try a different search.
          </div>
        }
      />
    </>
  );
}

function SkillsUnavailable() {
  return (
    <Callout tone='neutral' icon={<Icons.info size={16} />}>
      The skills library isn&apos;t available on this server yet. Agents can still carry inline
      skills in their Runtime settings.
    </Callout>
  );
}

function SkillsEmptyState({ newHref }: { newHref: string }) {
  const points = [
    {
      icon: <Icons.description size={17} />,
      text: 'A skill is a SKILL.md: a name, a description of when to use it, and markdown instructions.'
    },
    {
      icon: <Icons.bolt size={17} />,
      text: 'Agents see only the description until the model activates the skill — then it reads the rest.'
    },
    {
      icon: <Icons.toolsCrossed size={17} />,
      text: 'Allowed tools name the tools the skill relies on; agents missing one are flagged.'
    }
  ];
  return (
    <div className='bg-card border-border flex flex-col items-center gap-5 rounded-card border px-5 py-12 text-center'>
      <SkillTile size={48} />
      <div className='flex max-w-[520px] flex-col gap-1.5'>
        <h3 className='text-ink text-title font-semibold'>No skills yet</h3>
        <p className='text-ink-3 text-body'>
          Reusable know-how any agent in this environment can load on demand. Write one here or
          import an existing SKILL.md.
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
        New skill
      </Link>
    </div>
  );
}
