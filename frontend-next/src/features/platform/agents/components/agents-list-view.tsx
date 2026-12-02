'use client';

import * as React from 'react';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useQueries, useSuspenseQuery } from '@tanstack/react-query';
import { parseAsString, parseAsStringEnum, useQueryState } from 'nuqs';
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { IconTile } from '@/components/platform/ds';
import { SYNC_STATUS_LABEL } from '@/components/platform/status-colors';
import { useDebounce } from '@/hooks/use-debounce';
import { cn } from '@/lib/utils';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import { modelConfigsQueryOptions } from '@/features/platform/model-configs/api/queries';
import { agentGraphQueryOptions } from '@/features/platform/conversations/api/queries';
import { agentsQueryOptions } from '../api/queries';
import { AgentCellAction } from './agent-cell-action';
import {
  FilterMenuButton,
  GridTable,
  ListSearch,
  SyncStatusPill,
  relativeTime
} from './list-primitives';
import type { GridColumn } from './list-primitives';
import { ListPageHeader, PRIMARY_LINK_BUTTON } from './page-header';
import type { Agent, AgentGraph, SyncStatus } from '@/types/platform';
import { ModelIcon } from '@/components/icons/model-icon';
// `ssr: false` dynamic import, not a static one: merely importing this module at top
// level (which pulls in `@xyflow/react`/`dagre`) crashes this whole page's SSR with a stack
// overflow, regardless of the view toggle ever being set to `'flow'`. Same bug class as ChatWindow
// in agent-form.tsx and XRayGraph in conversation-detail-view.tsx.
const AgentsHierarchyGraph = dynamic(
  () => import('./agents-hierarchy-graph').then((m) => m.AgentsHierarchyGraph),
  { ssr: false, loading: () => <Skeleton active paragraph={{ rows: 8 }} /> }
);

/**
 * Agents list — table and flow views, 2026-11 redesign.
 *
 * Renders its own page header (title + Table/Flow segmented toggle + "New agent"), not
 * `PageContainer`'s, because the toggle is client state (`?view=flow`, via nuqs) that the header and
 * the body share. Table mode is a framed antd table: icon tile + name + "Main" brand pill +
 * description, model (resolved from the project's model configs), capabilities (granted tools / KBs
 * / subagents), delegates-to, sync status pill, edited time (`updatedAt`) and a row menu.
 *
 * Capabilities and delegates-to are composed from one `GET .../agents/{id}/graph` per agent (the
 * same endpoint the conversation x-ray uses — tools, knowledge bases and subagent edges in a single
 * call), fetched in parallel with `useQueries`; cells show "—" until each resolves. The same data
 * drives the "isn't reachable yet" callout: a non-main agent that no other agent lists as a subagent
 * edge can never receive a conversation. Filters (search / Status / Model) are client-side — `GET
 * .../agents` returns the full env-scoped list with no query params.
 */
export function AgentsListView({
  orgId,
  projectId,
  envId
}: {
  orgId: string;
  projectId: string;
  envId: string;
}) {
  const { data: agents } = useSuspenseQuery(agentsQueryOptions(envId));
  const { data: environment } = useSuspenseQuery(environmentQueryOptions(envId));
  const { data: modelConfigs } = useSuspenseQuery(modelConfigsQueryOptions(projectId));
  const base = `/orgs/${orgId}/projects/${projectId}/env/${envId}/agents`;

  const [view, setView] = useQueryState(
    'view',
    parseAsStringEnum(['table', 'flow'] as const).withDefault('table')
  );
  const [search, setSearch] = useQueryState('q', parseAsString.withDefault(''));
  const debouncedSearch = useDebounce(search, 250);
  const [statusFilter, setStatusFilter] = React.useState<SyncStatus | null>(null);
  const [modelFilter, setModelFilter] = React.useState<string | null>(null);

  const graphQueries = useQueries({
    queries: agents.map((a) => ({ ...agentGraphQueryOptions(envId, a.id), staleTime: 30_000 }))
  });
  // Stable identity across renders unless a graph actually (re)loads — the flow view memoizes its
  // dagre layout on this map.
  const graphsVersion = graphQueries.map((q) => q.dataUpdatedAt).join();
  const graphByAgent = React.useMemo(
    () => new Map<string, AgentGraph | undefined>(agents.map((a, i) => [a.id, graphQueries[i]?.data])),
    // eslint-disable-next-line react-hooks/exhaustive-deps -- graphsVersion tracks graphQueries' data
    [agents, graphsVersion]
  );
  const allGraphsLoaded = graphQueries.every((q) => q.isSuccess);

  const modelById = React.useMemo(() => new Map(modelConfigs.map((m) => [m.id, m] as const)), [modelConfigs]);
  const modelNameById = React.useMemo(
    () => new Map(modelConfigs.map((m) => [m.id, m.modelName] as const)),
    [modelConfigs]
  );
  const agentById = React.useMemo(() => new Map(agents.map((a) => [a.id, a] as const)), [agents]);
  const mainAgent = environment.mainAgentId ? agentById.get(environment.mainAgentId) : undefined;

  // Main agent first, then top-level agents, then subagents (alphabetical within each tier).
  const orderedAgents = React.useMemo(() => {
    const tierRank = (agent: Agent): number =>
      agent.id === environment.mainAgentId ? 0 : agent.parentAgentId ? 1 : 2;
    return agents.toSorted((a, b) => tierRank(a) - tierRank(b) || a.name.localeCompare(b.name));
  }, [agents, environment.mainAgentId]);

  const filtered = orderedAgents.filter((a) => {
    if (statusFilter && a.syncStatus !== statusFilter) return false;
    if (modelFilter && a.modelConfigId !== modelFilter) return false;
    const q = debouncedSearch.trim().toLowerCase();
    if (!q) return true;
    return [a.name, a.slug, a.description ?? ''].some((s) => s.toLowerCase().includes(q));
  });

  // Agents no edge points at (and that aren't the env's main agent) can't receive a conversation.
  const childIds = new Set<string>();
  for (const g of graphByAgent.values()) g?.subagents.forEach((s) => childIds.add(s.id));
  const unreachable = allGraphsLoaded
    ? agents.filter((a) => a.id !== environment.mainAgentId && !childIds.has(a.id))
    : [];

  const usedModelIds = [...new Set(agents.map((a) => a.modelConfigId).filter(Boolean))];

  const columns: GridColumn<Agent>[] = [
    {
      key: 'agent',
      title: 'Agent',
      track: '1.6fr',
      render: (record) => {
        const isMain = record.id === environment.mainAgentId;
        // Tile tone mirrors the design: brand = main agent, primary = reachable, neutral = not yet
        // reachable by any delegation edge.
        const reachable = isMain || childIds.has(record.id) || !allGraphsLoaded;
        return (
          <div className='flex min-w-0 items-center gap-3'>
            <IconTile tone={isMain ? 'brand' : reachable ? 'primary' : 'neutral'} size={32}>
              {isMain ? <Icons.xray size={19} /> : <Icons.agents size={19} />}
            </IconTile>
            <div className='flex min-w-0 flex-col gap-0.5'>
              <div className='flex items-center gap-2 font-semibold'>
                <Link
                  href={`${base}/${record.id}`}
                  className='text-ink truncate underline-offset-2 hover:underline'
                >
                  {record.name}
                </Link>
                {isMain && (
                  <span className='bg-brand-soft text-brand rounded-full px-[7px] py-px text-caption font-medium'>
                    Main
                  </span>
                )}
              </div>
              <div className='text-ink-4 truncate text-xs'>
                {record.description || <span className='font-mono'>{record.slug}</span>}
              </div>
            </div>
          </div>
        );
      }
    },
    {
      key: 'model',
      title: 'Model',
      track: '1fr',
      render: (record) => {
        const model = modelById.get(record.modelConfigId);
        return model ? (
          <span className='inline-flex min-w-0 items-center gap-1.5'>
            <ModelIcon model={model.modelName} provider={model.provider} size={16} variant='bare' />
            <span className='truncate'>{model.modelName}</span>
          </span>
        ) : (
          <span className='text-warning inline-flex items-center gap-1.5'>
            <Icons.warning size={16} />
            Not set
          </span>
        );
      }
    },
    {
      key: 'capabilities',
      title: 'Capabilities',
      track: '1.2fr',
      render: (record) => {
        const graph = graphByAgent.get(record.id);
        const items = [
          { icon: <Icons.tools size={16} />, count: graph?.tools.length, label: 'tools' },
          { icon: <Icons.book size={16} />, count: graph?.knowledgeBases.length, label: 'knowledge bases' },
          { icon: <Icons.braces size={16} />, count: graph?.subagents.length, label: 'subagents' }
        ];
        return (
          <span className='text-ink-2 flex items-center gap-3'>
            {items.map((it) => (
              <span
                key={it.label}
                className='flex items-center gap-1'
                title={graph ? `${it.count} ${it.label}` : undefined}
              >
                <span className='text-ink-4 flex'>{it.icon}</span>
                {graph ? it.count : '—'}
              </span>
            ))}
          </span>
        );
      }
    },
    {
      key: 'delegates',
      title: 'Delegates to',
      track: '1fr',
      render: (record) => {
        const graph = graphByAgent.get(record.id);
        if (!graph) return <span className='text-ink-5'>—</span>;
        const delegates = graph.subagents.filter((s) => s.canDelegate);
        if (delegates.length === 0) return <span className='text-ink-5'>None</span>;
        return (
          <span className='text-ink-2 flex min-w-0 items-center gap-1.5'>
            <Icons.cornerDownRight size={16} className='text-ink-4 shrink-0' />
            <span className='truncate'>
              {delegates[0].name ?? delegates[0].slug}
              {delegates.length > 1 && <span className='text-ink-4'> +{delegates.length - 1}</span>}
            </span>
          </span>
        );
      }
    },
    {
      key: 'status',
      title: 'Status',
      track: '120px',
      render: (record) => <SyncStatusPill status={record.syncStatus} />
    },
    {
      key: 'edited',
      title: 'Edited',
      track: '110px',
      render: (record) => (
        <span className='text-ink-5 text-xs whitespace-nowrap' title={record.updatedAt}>
          {relativeTime(record.updatedAt) ?? '—'}
        </span>
      )
    },
    {
      key: 'actions',
      track: '40px',
      render: (record) => (
        <AgentCellAction data={record} orgId={orgId} projectId={projectId} envId={envId} />
      )
    }
  ];

  const hasActiveFilters = !!statusFilter || !!modelFilter || debouncedSearch.trim().length > 0;

  return (
    <div className='flex flex-col gap-5'>
      <ListPageHeader
        title='Agents'
        description={
          view === 'flow'
            ? 'How conversations route: the main agent delegates to subagents, each using its granted tools.'
            : 'Each agent is one YAML file on this branch.'
        }
        actions={
          <>
            <ViewToggle value={view} onChange={(v) => void setView(v === 'table' ? null : v)} />
            <Link href={`${base}/new`} className={PRIMARY_LINK_BUTTON}>
              <Icons.add size={17} />
              New agent
            </Link>
          </>
        }
      />

      {view === 'flow' ? (
        <AgentsHierarchyGraph
          agents={agents}
          graphs={graphByAgent}
          modelNameById={modelNameById}
          mainAgentId={environment.mainAgentId ?? null}
          orgId={orgId}
          projectId={projectId}
          envId={envId}
        />
      ) : (
        <>
          <div className='flex flex-wrap items-center gap-2'>
            <ListSearch value={search} onChange={(v) => void setSearch(v || null)} placeholder='Search agents' />
            <FilterMenuButton<SyncStatus>
              label='Status'
              icon={<Icons.filter size={17} />}
              value={statusFilter}
              onChange={setStatusFilter}
              options={(['CLEAN', 'DIRTY', 'CONFLICT'] as const).map((s) => ({
                value: s,
                label: SYNC_STATUS_LABEL[s]
              }))}
            />
            <FilterMenuButton<string>
              label='Model'
              icon={<Icons.models size={17} />}
              value={modelFilter}
              onChange={setModelFilter}
              options={usedModelIds.map((id) => ({ value: id, label: modelById.get(id)?.modelName ?? id }))}
            />
          </div>

          <GridTable<Agent>
            columns={columns}
            rows={filtered}
            rowKey={(a) => a.id}
            empty={
              <div className='text-ink-4 flex flex-col items-center gap-1 px-5 py-10 text-body'>
                <span className='text-ink font-medium'>
                  {hasActiveFilters ? 'No agents match your filters' : 'No agents yet'}
                </span>
                {hasActiveFilters
                  ? 'Try a different search or clear the filter.'
                  : 'Create one to get started — it maps 1:1 to a git-tracked YAML file.'}
              </div>
            }
          />

          {unreachable.map((agent) => (
            <div
              key={agent.id}
              className='bg-primary-soft text-primary-text flex items-center gap-2.5 rounded-tile px-4 py-3 text-body'
            >
              <Icons.bulb size={19} className='shrink-0' />
              <div className='min-w-0 flex-1'>
                {mainAgent
                  ? `${agent.name} isn't reachable yet. Add it as a subagent of ${mainAgent.name} so conversations can be routed to it.`
                  : `${agent.name} isn't reachable yet — no agent delegates to it.`}
              </div>
              {mainAgent && (
                <Link
                  href={`${base}/${mainAgent.id}/subagents`}
                  className='text-primary-text hover:text-primary-text font-medium hover:underline'
                >
                  Add to {mainAgent.name}
                </Link>
              )}
            </div>
          ))}
        </>
      )}
    </div>
  );
}

/** The header's Table / Flow segmented toggle. */
function ViewToggle({
  value,
  onChange
}: {
  value: 'table' | 'flow';
  onChange: (value: 'table' | 'flow') => void;
}) {
  const options = [
    { value: 'table' as const, label: 'Table', icon: <Icons.table size={17} /> },
    { value: 'flow' as const, label: 'Flow', icon: <Icons.sitemap size={17} /> }
  ];
  return (
    <div className='bg-surface-sunken inline-flex items-center gap-0.5 rounded-input p-[3px] text-body'>
      {options.map((o) => (
        <button
          key={o.value}
          type='button'
          onClick={() => onChange(o.value)}
          aria-pressed={o.value === value}
          className={cn(
            'inline-flex items-center gap-1.5 rounded-nav px-2.5 py-[5px] transition-colors',
            o.value === value ? 'bg-card text-ink shadow-sm font-medium' : 'text-ink-3 hover:text-ink'
          )}
        >
          {o.icon}
          {o.label}
        </button>
      ))}
    </div>
  );
}
