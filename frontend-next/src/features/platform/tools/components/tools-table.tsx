'use client';

import * as React from 'react';
import Link from 'next/link';
import { useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { parseAsString, useQueryState } from 'nuqs';
import { Dropdown } from 'antd';
import type { MenuProps } from 'antd';
import { Icons } from '@/components/icons';
import { IconTile, type PillTone } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { useDebounce } from '@/hooks/use-debounce';
import { agentsQueryOptions, agentToolGrantsQueryOptions } from '@/features/platform/agents/api/queries';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import { toolCallHistoryQueryOptions } from '@/features/platform/tool-call-history/api/queries';
import {
  GridTable,
  InlineSegments,
  ListSearch,
  SyncStatusPill,
  type GridColumn
} from '@/features/platform/agents/components/list-primitives';
import type { Agent, Tool, ToolKind } from '@/types/platform';
import { toolsQueryOptions } from '../api/queries';
import { BrandIcon } from '@/components/icons/brands';
import { toolBrand } from '@/components/icons/type-icons';

type KindGroup = 'HTTP' | 'MCP' | 'BUILTIN' | 'JS';

const KIND_GROUP: Record<ToolKind, KindGroup> = {
  HTTP: 'HTTP',
  MCP_SERVER: 'MCP',
  JAVA_BEAN: 'BUILTIN',
  LANGCHAIN4J_BUILTIN: 'BUILTIN',
  JAVASCRIPT: 'JS'
};

const KIND_GROUP_LABEL: Record<KindGroup, string> = {
  HTTP: 'HTTP',
  MCP: 'MCP',
  BUILTIN: 'Built-in',
  JS: 'JavaScript'
};

const KIND_TONE: Record<KindGroup, PillTone> = {
  HTTP: 'primary',
  MCP: 'brand',
  BUILTIN: 'neutral',
  JS: 'warning'
};

/**
 * Icon tile for a tool — shared with the tool editor header. HTTP / MCP tools whose URL matches a
 * known service show that service's logo; otherwise MCP, JavaScript and Java-bean tools show their
 * kind's mark (`toolBrand`), and HTTP / LangChain4j built-ins the kind's glyph.
 */
export function ToolKindTile({ kind, binding, size = 32 }: { kind: ToolKind; binding?: unknown; size?: number }) {
  const brand = toolBrand(kind, binding);
  if (brand) return <BrandIcon provider={brand} size={size} decorative />;
  const group = KIND_GROUP[kind] ?? 'BUILTIN';
  const iconSize = Math.round(size * 0.56);
  const icon =
    group === 'HTTP' ? (
      <Icons.http size={iconSize} />
    ) : group === 'MCP' ? (
      <Icons.plug size={iconSize} />
    ) : group === 'JS' ? (
      <Icons.code size={iconSize} />
    ) : (
      <Icons.bolt size={iconSize} />
    );
  return (
    <IconTile tone={KIND_TONE[group]} size={size}>
      {icon}
    </IconTile>
  );
}

/** "GET" for an HTTP tool (its real method), otherwise the kind's short label. */
export function toolKindBadge(tool: Pick<Tool, 'kind' | 'implementationBinding'>): string {
  const group = KIND_GROUP[tool.kind] ?? 'BUILTIN';
  if (group === 'HTTP') {
    const method = (tool.implementationBinding as { method?: unknown } | undefined)?.method;
    return typeof method === 'string' ? method : 'HTTP';
  }
  return KIND_GROUP_LABEL[group];
}

/**
 * Tools list (2026-11 redesign). Framed antd table: kind icon tile + mono slug +
 * description, kind badge (an HTTP tool shows its real method), "Granted to", "Last 24h" calls,
 * sync status pill, and a row menu. Filter row: search (client-side, `?q=`) + kind segments with
 * real counts.
 *
 * Composed only from endpoints this frontend already calls, no new backend:
 * - "Granted to": the env's agents list + one `GET .../agents/{id}/tool-grants` per agent
 *   (`useQueries`), inverted into tool → agents. "—" while loading.
 * - "Last 24h": one `GET .../tool-call-history?from=<24h ago>&limit=1000` grouped by `toolName`
 *   (= the tool's slug). That endpoint only records DIRECT agent tool calls (never a delegated
 *   subagent's own calls — documented backend limitation) and caps at 1000 rows, so this is a
 *   floor, not an exact count, on very busy environments.
 */
export function ToolsTable({
  orgId,
  projectId,
  envId
}: {
  orgId: string;
  projectId: string;
  envId: string;
}) {
  const { data: tools } = useSuspenseQuery(toolsQueryOptions(envId));
  const { data: agents = [] } = useQuery(agentsQueryOptions(envId));
  const { data: environment } = useQuery(environmentQueryOptions(envId));
  const base = `/orgs/${orgId}/projects/${projectId}/env/${envId}`;

  const [search, setSearch] = useQueryState('q', parseAsString.withDefault(''));
  const debouncedSearch = useDebounce(search, 250);
  const [kindFilter, setKindFilter] = React.useState<KindGroup | 'ALL'>('ALL');

  // Fixed once per mount so the query key (and therefore the request) is stable.
  const [since] = React.useState(() => new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString());
  const historyQuery = useQuery(toolCallHistoryQueryOptions(envId, { from: since, limit: 1000 }));
  const statsBySlug = React.useMemo(() => {
    const map = new Map<string, { calls: number; failed: number }>();
    for (const entry of historyQuery.data ?? []) {
      const s = map.get(entry.toolName) ?? { calls: 0, failed: 0 };
      s.calls += 1;
      if (!entry.success) s.failed += 1;
      map.set(entry.toolName, s);
    }
    return map;
  }, [historyQuery.data]);

  const grantQueries = useQueries({
    queries: agents.map((a) => ({ ...agentToolGrantsQueryOptions(envId, a.id), staleTime: 30_000 }))
  });
  const grantsLoaded = agents.length > 0 && grantQueries.every((q) => q.isSuccess);
  const grantsVersion = grantQueries.map((q) => q.dataUpdatedAt).join();
  const agentsByTool = React.useMemo(() => {
    const map = new Map<string, Agent[]>();
    agents.forEach((agent, i) => {
      for (const grant of grantQueries[i]?.data ?? []) {
        map.set(grant.id, [...(map.get(grant.id) ?? []), agent]);
      }
    });
    return map;
    // eslint-disable-next-line react-hooks/exhaustive-deps -- grantsVersion tracks grantQueries' data
  }, [agents, grantsVersion]);

  const counts = new Map<KindGroup, number>();
  tools.forEach((t) => {
    const g = KIND_GROUP[t.kind] ?? 'BUILTIN';
    counts.set(g, (counts.get(g) ?? 0) + 1);
  });

  const filtered = tools.filter((t) => {
    if (kindFilter !== 'ALL' && (KIND_GROUP[t.kind] ?? 'BUILTIN') !== kindFilter) return false;
    const q = debouncedSearch.trim().toLowerCase();
    return !q || t.slug.toLowerCase().includes(q) || (t.description ?? '').toLowerCase().includes(q);
  });

  const columns: GridColumn<Tool>[] = [
    {
      key: 'tool',
      title: 'Tool',
      track: '1.8fr',
      render: (tool) => (
        <Link href={`${base}/tools/${tool.id}`} className='group flex min-w-0 items-center gap-3'>
          <ToolKindTile kind={tool.kind} binding={tool.implementationBinding} />
          <span className='flex min-w-0 flex-col gap-0.5'>
            <span className='text-ink truncate font-mono font-medium underline-offset-2 group-hover:underline'>
              {tool.slug}
            </span>
            <span className='text-ink-4 truncate text-xs'>{tool.description || '—'}</span>
          </span>
        </Link>
      )
    },
    {
      key: 'kind',
      title: 'Kind',
      track: '110px',
      render: (tool) => {
        const group = KIND_GROUP[tool.kind] ?? 'BUILTIN';
        return (
          <span
            className={cn(
              'rounded-tag px-2 py-0.5 text-label',
              group === 'MCP' ? 'bg-brand-soft text-brand-text' : 'bg-surface-sunken text-ink-2',
              group === 'HTTP' && 'font-mono'
            )}
          >
            {toolKindBadge(tool)}
          </span>
        );
      }
    },
    {
      key: 'granted',
      title: 'Granted to',
      track: '1fr',
      render: (tool) => {
        if (!grantsLoaded) return <span className='text-ink-5'>—</span>;
        const granted = agentsByTool.get(tool.id) ?? [];
        if (granted.length === 0) return <span className='text-ink-5'>Not granted</span>;
        return (
          <span className='text-ink-2 flex min-w-0 items-center gap-1.5' title={granted.map((a) => a.name).join(', ')}>
            {granted.slice(0, 3).map((a) =>
              a.id === environment?.mainAgentId ? (
                <Icons.xray key={a.id} size={16} className='text-brand shrink-0' />
              ) : (
                <Icons.agents key={a.id} size={16} className='text-primary shrink-0' />
              )
            )}
            <span className='truncate'>{granted.length === 1 ? granted[0].name : `${granted.length} agents`}</span>
          </span>
        );
      }
    },
    {
      key: 'calls',
      title: 'Last 24h',
      track: '150px',
      render: (tool) => {
        if (historyQuery.isLoading) return <span className='text-ink-5'>—</span>;
        if (historyQuery.isError) return <span className='text-ink-5' title="Couldn't load call history">—</span>;
        const stats = statsBySlug.get(tool.slug);
        if (!stats) return <span className='text-ink-5 text-xs'>No calls</span>;
        return (
          <span className='flex flex-col justify-center gap-0.5'>
            <span className='text-ink font-mono text-xs'>
              {stats.calls.toLocaleString()} {stats.calls === 1 ? 'call' : 'calls'}
            </span>
            {stats.failed > 0 && <span className='text-destructive text-label'>{stats.failed} failed</span>}
          </span>
        );
      }
    },
    {
      key: 'status',
      title: 'Status',
      track: '120px',
      render: (tool) => <SyncStatusPill status={tool.syncStatus} />
    },
    {
      key: 'actions',
      track: '40px',
      render: (tool) => <ToolRowMenu tool={tool} base={base} />
    }
  ];

  const segmentOptions: { value: KindGroup | 'ALL'; label: string; count: number }[] = [
    { value: 'ALL', label: 'All', count: tools.length },
    ...(['HTTP', 'MCP', 'BUILTIN', 'JS'] as const)
      .filter((g) => (counts.get(g) ?? 0) > 0)
      .map((g) => ({ value: g, label: KIND_GROUP_LABEL[g], count: counts.get(g) ?? 0 }))
  ];
  const hasActiveFilters = kindFilter !== 'ALL' || debouncedSearch.trim().length > 0;

  return (
    <>
      <div className='flex flex-wrap items-center gap-2'>
        <ListSearch value={search} onChange={(v) => void setSearch(v || null)} placeholder='Search tools' />
        {tools.length > 0 && <InlineSegments value={kindFilter} onChange={setKindFilter} options={segmentOptions} />}
      </div>
      <GridTable<Tool>
        columns={columns}
        rows={filtered}
        rowKey={(t) => t.id}
        empty={
          <div className='text-ink-4 flex flex-col items-center gap-1 px-5 py-10 text-body'>
            <span className='text-ink font-medium'>{hasActiveFilters ? 'No tools match your filters' : 'No tools yet'}</span>
            {hasActiveFilters
              ? 'Try a different search or kind.'
              : 'Add one to get started — it maps 1:1 to a git-tracked YAML file.'}
          </div>
        }
      />
    </>
  );
}

function ToolRowMenu({ tool, base }: { tool: Tool; base: string }) {
  const href = `${base}/tools/${tool.id}`;
  const items: MenuProps['items'] = [
    { key: 'edit', icon: <Icons.edit size={14} />, label: <Link href={href}>Edit</Link> },
    {
      key: 'params',
      icon: <Icons.adjustments size={14} />,
      label: <Link href={`${href}?tab=parameters`}>Parameters</Link>
    },
    { key: 'runs', icon: <Icons.history size={14} />, label: <Link href={`${href}?tab=runs`}>Runs</Link> }
  ];
  return (
    <Dropdown menu={{ items }} trigger={['click']} placement='bottomRight'>
      {/* Row "…" menu: an 18px more_horiz glyph in ink-4 (plain button, styled
          to the design's row-action chrome). */}
      <span>
        <button
          type='button'
          aria-label='Open menu'
          title='Open menu'
          className='text-ink-4 hover:bg-hover-wash hover:text-ink flex size-7 items-center justify-center rounded-nav transition-colors'
        >
          <Icons.dots size={18} />
        </button>
      </span>
    </Dropdown>
  );
}
