'use client';

import * as React from 'react';
import { useSuspenseQuery } from '@tanstack/react-query';
import { Input } from 'antd';
import { Icons } from '@/components/icons';
import { useFilteredRows } from '@/components/platform/use-filtered-rows';
import { usePlatformTableUrlState } from '@/components/platform/use-table-url-state';
import { projectsQueryOptions } from '../api/queries';
import { CreateProjectDrawer } from './create-project-drawer';
import { NewProjectCard, ProjectCard } from './project-card';

/**
 * Projects list — no dedicated design screen, so it reuses the 20 Organization page's project-card
 * language: a search field above a 3-up grid of `ProjectCard`s ending in the dashed "New project"
 * tile. Search keeps its URL-persisted `usePlatformTableUrlState` `search`/`setSearch` pair (the
 * hook's sort/pagination fields don't apply to a card grid). Also exported as `ProjectsGrid` for the
 * org overview's narrower two-column variant.
 */
export function ProjectsListView({ orgId }: { orgId: string }) {
  return <ProjectsGrid orgId={orgId} columns={3} />;
}

export function ProjectsGrid({ orgId, columns, title }: { orgId: string; columns: 2 | 3; title?: string }) {
  const { data: projects } = useSuspenseQuery(projectsQueryOptions(orgId));
  const { search, setSearch } = usePlatformTableUrlState({ noun: 'project' });
  const { rows, hasActiveFilters } = useFilteredRows(projects, search, ['name', 'slug']);
  const [createOpen, setCreateOpen] = React.useState(false);

  return (
    <div className='flex flex-col gap-3.5'>
      <div className='flex items-center justify-between gap-4'>
        {title ? <h3 className='text-ink text-base font-semibold'>{title}</h3> : <span />}
        <Input
          allowClear
          value={search}
          onChange={(e) => setSearch(e.target.value)}
          placeholder='Search projects'
          prefix={<Icons.search className='text-ink-5 mr-1 size-[17px]' />}
          className='h-8 w-60 max-w-full text-body'
        />
      </div>
      {rows.length === 0 && hasActiveFilters ? (
        <div className='border-border bg-card text-ink-4 rounded-card border px-5 py-8 text-center text-body'>
          No projects match “{search}”.
        </div>
      ) : (
        <div className={columns === 3 ? 'grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3' : 'grid grid-cols-1 gap-4 md:grid-cols-2'}>
          {rows.map((p) => (
            <ProjectCard key={p.id} orgId={orgId} project={p} />
          ))}
          {!hasActiveFilters && <NewProjectCard orgId={orgId} onClick={() => setCreateOpen(true)} />}
        </div>
      )}
      <CreateProjectDrawer orgId={orgId} open={createOpen} onOpenChange={setCreateOpen} />
    </div>
  );
}
