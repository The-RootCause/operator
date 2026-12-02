'use client';

import { useState } from 'react';
import { useRouter } from 'next/navigation';
import { useSuspenseQueries } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { parseAsString, useQueryState } from 'nuqs';
import { Card, Empty, Select, Space, Switch, Tooltip, Typography } from 'antd';
import { Icons } from '@/components/icons';
import { AlertModal } from '@/components/modal/alert-modal';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { DataTable } from '@/components/platform/data-table/data-table';
import { DataTableColumnHeader } from '@/components/platform/data-table/data-table-column-header';
import {
  DataTableFilterSidebar,
  type FilterSidebarSection
} from '@/components/platform/data-table/data-table-filter-sidebar';
import { useDataTable } from '@/components/platform/data-table/use-data-table';
import { useDebounce } from '@/hooks/use-debounce';
import { agentQueryOptions } from '../../api/queries';
import { subagentCandidatesQueryOptions, subagentsQueryOptions } from '../api/queries';
import { useRemoveSubagent, useUpsertSubagent, type UpsertSubagentInput } from '../api/mutations';
import type { SubagentEdgeMode, SubagentEdgeView } from '@/types/platform';
import { SubagentModeControl } from './subagent-mode-control';

const { Text, Title } = Typography;

type SubagentBooleanFlag = 'canDelegate' | 'canReadOutput' | 'isVisible';

const FLAG_COLUMNS: { key: SubagentBooleanFlag; label: string; help: string }[] = [
  {
    key: 'canDelegate',
    label: 'Can delegate',
    help: 'This agent can call the subagent as a tool — hand it a task and let it act.'
  },
  {
    key: 'canReadOutput',
    label: 'Can read output',
    help: "This agent can see the subagent's results directly, separate from delegating to it."
  },
  {
    key: 'isVisible',
    label: 'Visible',
    help: 'Whether this subagent relationship is surfaced to the agent (e.g. listed as an available subagent).'
  }
];

function FlagHeader({ label, help }: { label: string; help: string }) {
  return (
    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
      {label}
      <Tooltip title={help}>
        <Icons.info size={14} style={{ color: 'var(--ant-color-text-tertiary)' }} />
      </Tooltip>
    </span>
  );
}

/**
 * Subagents view. Migrated off
 * `PlatformTable`/antd `Table` onto the shared TanStack + shadcn `data-table` kit (see
 * `agents-list-view.tsx`'s header comment for why) — same three independent permission flags per
 * edge (still plain antd `Switch`, not part of this engine swap), same "candidates" picker for
 * adding a new subagent, same optimistic toggle/remove behavior (see `../api/mutations.ts`).
 */
export function SubagentsView({
  orgId,
  projectId,
  envId,
  agentId
}: {
  orgId: string;
  projectId: string;
  envId: string;
  agentId: string;
}) {
  const router = useRouter();
  // One parallel suspense batch, not three sequential `useSuspenseQuery` calls: serially, each call
  // suspended the half-rendered component again (a three-step request waterfall), and a component
  // that suspends mid-render after earlier hooks already ran is the classic source of React's "Can't
  // perform a React state update on a component that hasn't mounted yet" warning.
  const [{ data: agent }, { data: subagents }, { data: candidates }] = useSuspenseQueries({
    queries: [
      agentQueryOptions(envId, agentId),
      subagentsQueryOptions(envId, agentId),
      subagentCandidatesQueryOptions(envId, agentId)
    ]
  });
  const upsertSubagent = useUpsertSubagent(envId, agentId);
  const removeSubagent = useRemoveSubagent(envId, agentId);

  const [pendingRemoval, setPendingRemoval] = useState<SubagentEdgeView | null>(null);
  const [search, setSearch] = useQueryState('q', parseAsString.withDefault(''));
  const debouncedSearch = useDebounce(search, 300);

  function handleAdd(candidateId: string) {
    const candidate = candidates.find((c) => c.id === candidateId);
    if (!candidate) return;
    const input: UpsertSubagentInput = {
      childAgentId: candidate.id,
      childName: candidate.name,
      childSlug: candidate.slug,
      canDelegate: true,
      canReadOutput: true,
      isVisible: true,
      entryCondition: '',
      exitCondition: ''
    };
    upsertSubagent.mutate(input);
  }

  function handleToggle(edge: SubagentEdgeView, key: SubagentBooleanFlag, checked: boolean) {
    upsertSubagent.mutate({
      childAgentId: edge.childAgentId,
      canDelegate: edge.canDelegate,
      canReadOutput: edge.canReadOutput,
      isVisible: edge.isVisible,
      entryCondition: edge.entryCondition ?? '',
      exitCondition: edge.exitCondition ?? '',
      [key]: checked
    });
  }

  function handleModeChange(edge: SubagentEdgeView, mode: SubagentEdgeMode) {
    upsertSubagent.mutate({
      childAgentId: edge.childAgentId,
      canDelegate: edge.canDelegate,
      canReadOutput: edge.canReadOutput,
      isVisible: edge.isVisible,
      entryCondition: edge.entryCondition ?? '',
      exitCondition: edge.exitCondition ?? '',
      mode
    });
  }

  function handleConfirmRemove() {
    if (!pendingRemoval) return;
    removeSubagent.mutate(pendingRemoval.childAgentId, {
      onSettled: () => setPendingRemoval(null)
    });
  }

  function openDetail(edge: SubagentEdgeView) {
    router.push(
      `/orgs/${orgId}/projects/${projectId}/env/${envId}/agents/${agentId}/subagents/${edge.childAgentId}`
    );
  }

  const columns: ColumnDef<SubagentEdgeView>[] = [
    {
      accessorKey: 'childName',
      header: ({ column }) => <DataTableColumnHeader column={column} title='Subagent' />,
      cell: ({ row }) => (
        <div>
          <div className='font-medium'>{row.original.childName}</div>
          <span className='block font-mono text-xs text-muted-foreground'>
            {row.original.childSlug}
          </span>
        </div>
      )
    },
    {
      id: 'mode',
      header: () => (
        <FlagHeader
          label='Mode'
          help='Delegate: runs as a tool and returns its answer. Transfer: takes over the conversation until it hands it back.'
        />
      ),
      enableSorting: false,
      cell: ({ row }) => (
        <SubagentModeControl
          mode={row.original.mode}
          childName={row.original.childName}
          onChange={(mode) => handleModeChange(row.original, mode)}
        />
      )
    },
    ...FLAG_COLUMNS.map(
      (col): ColumnDef<SubagentEdgeView> => ({
        id: col.key,
        header: () => <FlagHeader label={col.label} help={col.help} />,
        enableSorting: false,
        cell: ({ row }) => (
          <Switch
            checked={row.original[col.key]}
            onChange={(checked) => handleToggle(row.original, col.key, checked)}
            onClick={(_checked, e) => e.stopPropagation()}
            aria-label={`${col.label} for ${row.original.childName}`}
          />
        )
      })
    ),
    {
      id: 'actions',
      header: '',
      enableSorting: false,
      enableHiding: false,
      cell: ({ row }) => (
        <div className='flex justify-end'>
          <Tooltip title={`Remove ${row.original.childName}`}>
            <Icons.trash
              size={14}
              role='button'
              aria-label={`Remove ${row.original.childName}`}
              style={{ cursor: 'pointer', color: 'var(--ant-color-text-tertiary)' }}
              onClick={(e) => {
                e.stopPropagation();
                setPendingRemoval(row.original);
              }}
            />
          </Tooltip>
        </div>
      )
    }
  ];

  const { table } = useDataTable({
    data: subagents,
    columns,
    globalFilter: debouncedSearch,
    columnIds: ['childName']
  });

  const [showSidebar, setShowSidebar] = useState(true);

  // Only filter here is free-text search by name — single-`custom`-section sidebar, same treatment
  // as `model-configs-table.tsx`/`webhooks-table.tsx`. Gated on the same `subagents.length > 4`
  // threshold the old toolbar used (a handful of rows doesn't need a search UI at all).
  const sections: FilterSidebarSection[] = [
    {
      type: 'custom',
      id: 'search',
      title: 'Search',
      content: (
        <Input
          placeholder='Search subagents…'
          value={search}
          onChange={(e) => void setSearch(e.target.value || null)}
          className='h-8'
        />
      )
    }
  ];

  const filteredRowCount = table.getFilteredRowModel().rows.length;
  const totalRowCount = subagents.length;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 24 }}>
      <div>
        <Title level={4} style={{ margin: 0 }}>
          Subagents
        </Title>
        <Text type='secondary'>
          Other agents in this environment that <Text strong>{agent.name}</Text> can work with. Each
          subagent has three independent permissions — hover the info icons above for what they
          mean — and a mode: <Text strong>Delegate</Text> runs it as a tool that returns its answer,
          <Text strong> Transfer</Text> hands it the conversation until it hands it back. Open a
          subagent for its conditions, tool access, and nested subagents.
        </Text>
      </div>

      {subagents.length > 0 ? (
        <div className='flex gap-4'>
          {subagents.length > 4 && showSidebar && (
            <div className='w-[280px] shrink-0'>
              <div className='mb-2 px-1 text-sm font-semibold'>Filters</div>
              <DataTableFilterSidebar sections={sections} />
            </div>
          )}
          <div className='flex min-w-0 flex-col gap-3' style={{ width: 'fit-content', maxWidth: '100%' }}>
            {subagents.length > 4 && (
              <div className='flex items-center gap-3'>
                <Button variant='outline' size='sm' onClick={() => setShowSidebar((v) => !v)}>
                  <Icons.panelLeft className='size-4' />
                  {showSidebar ? 'Hide Controls' : 'Show Controls'}
                </Button>
                <span className='text-sm text-muted-foreground'>
                  {filteredRowCount} of {totalRowCount} row(s) filtered
                </span>
              </div>
            )}
            <DataTable
              table={table}
              onRowClick={openDetail}
              emptyState={{ title: 'No subagents added yet' }}
              filteredEmptyState={{
                title: 'No subagents match your search',
                description: 'Try a different search term.'
              }}
              hasActiveFilters={debouncedSearch.length > 0}
            />
          </div>
        </div>
      ) : (
        <Card>
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description={
              <Space orientation='vertical' size={4}>
                <Text strong>No subagents added yet</Text>
                <Text type='secondary'>Add one below to let {agent.name} delegate to it.</Text>
              </Space>
            }
          />
        </Card>
      )}

      <Card
        title={
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
            <Icons.add size={16} />
            Add subagent
          </span>
        }
      >
        {candidates.length > 0 ? (
          <>
            <Select
              style={{ width: 280 }}
              placeholder='Choose an agent to add…'
              value={null}
              onChange={handleAdd}
              options={candidates.map((candidate) => ({
                value: candidate.id,
                label: `${candidate.name} (${candidate.slug})`
              }))}
            />
            <p style={{ marginTop: 8, marginBottom: 0 }}>
              <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
                New subagents default to all three permissions enabled — adjust them in the table
                above right after adding.
              </Text>
            </p>
          </>
        ) : (
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description={
              // "No candidates" has two very different causes — say which one it is: every
              // eligible agent is already wired in, vs. there genuinely is nothing else to add.
              subagents.length > 0 ? (
                <Space orientation='vertical' size={4}>
                  <Text strong>Every eligible agent is already a subagent</Text>
                  <Text type='secondary'>
                    {`All the other agents ${agent.name} can delegate to are listed above. Create a new agent to add more.`}
                  </Text>
                </Space>
              ) : (
                <Space orientation='vertical' size={4}>
                  <Text strong>No other agents in this environment</Text>
                  <Text type='secondary'>
                    Create another agent in this environment first, then add it here.
                  </Text>
                </Space>
              )
            }
          />
        )}
      </Card>

      <AlertModal
        isOpen={pendingRemoval !== null}
        onClose={() => setPendingRemoval(null)}
        onConfirm={handleConfirmRemove}
        loading={removeSubagent.isPending}
        title={`Remove ${pendingRemoval?.childName ?? 'this subagent'}?`}
        description={`This removes the subagent relationship. ${agent.name} will no longer be able to delegate to or read output from ${pendingRemoval?.childName ?? 'it'}.`}
        confirmLabel='Remove'
      />
    </div>
  );
}
