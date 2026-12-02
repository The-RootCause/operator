'use client';

import * as React from 'react';
import { useSuspenseQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { announceChange } from '@/features/platform/environment-variables/lib/announce-change';
import { Button, Dropdown } from 'antd';
import type { TableColumnsType } from 'antd';
import { AlertModal } from '@/components/modal/alert-modal';
import { Icons } from '@/components/icons';
import { Mono, Pill } from '@/components/platform/ds';
import { PlatformTable } from '@/components/platform/platform-table';
import { useDeleteStateVariable } from '../api/mutations';
import { stateVariablesQueryOptions } from '../api/queries';
import type { StateVariableSummary } from '@/types/platform';

/**
 * List of an environment's declared `state.*` variables — the "Conversation state" tab of the
 * Variables page. 2026-11 redesign: moved back onto the framed antd `PlatformTable`
 * (white 12px card, eyebrow headers) so it matches the environment-variable matrix sitting in the
 * sibling tab; the shadcn `data-table` kit's muted header/`rounded-md` frame read as a different
 * component family on the same page. Short, human-curated list — no search/sort/filter.
 */
export function StateVariablesTable({
  envId,
  onEdit
}: {
  envId: string;
  onEdit: (variable: StateVariableSummary) => void;
}) {
  const { data: variables } = useSuspenseQuery(stateVariablesQueryOptions(envId));
  const deleteVariable = useDeleteStateVariable(envId);
  const [deleteTarget, setDeleteTarget] = React.useState<StateVariableSummary | null>(null);

  function handleConfirmDelete() {
    if (!deleteTarget) return;
    deleteVariable.mutate(deleteTarget.id, {
      onSuccess: (result) => {
        announceChange(result, `Deleted "${deleteTarget.key}"`);
        setDeleteTarget(null);
      },
      onError: () => toast.error("Couldn't delete state variable. Try again.")
    });
  }

  const columns: TableColumnsType<StateVariableSummary> = [
    {
      title: 'Key',
      dataIndex: 'key',
      render: (key: string, row) => (
        <div className='min-w-0'>
          <div className='text-ink font-mono text-body font-medium'>{key}</div>
          <div className='text-ink-4 mt-0.5 text-xs'>{row.description || 'No description'}</div>
        </div>
      )
    },
    {
      title: 'Type',
      dataIndex: 'type',
      width: 140,
      render: (type: string) => (
        <Pill tone='primary' mono>
          {type.toLowerCase()}
        </Pill>
      )
    },
    {
      title: 'Default value',
      dataIndex: 'defaultValue',
      render: (value: unknown) =>
        value === null || value === undefined ? (
          <span className='text-ink-5 text-body'>No default</span>
        ) : (
          <Mono className='text-ink-2'>{JSON.stringify(value)}</Mono>
        )
    },
    {
      key: 'actions',
      width: 56,
      align: 'right',
      render: (_, row) => (
        <Dropdown
          trigger={['click']}
          menu={{
            items: [
              { key: 'edit', label: 'Edit', icon: <Icons.edit size={14} />, onClick: () => onEdit(row) },
              {
                key: 'delete',
                label: 'Delete',
                danger: true,
                icon: <Icons.trash size={14} />,
                onClick: () => setDeleteTarget(row)
              }
            ]
          }}
        >
          <Button type='text' size='small' icon={<Icons.ellipsis size={16} />} aria-label='Row actions' />
        </Dropdown>
      )
    }
  ];

  return (
    <>
      <PlatformTable<StateVariableSummary>
        framed
        rowKey='id'
        columns={columns}
        dataSource={variables}
        emptyState={{
          title: 'No state variables declared yet',
          description: "Declare one to document what a conversation's state.<key> carries."
        }}
      />
      <AlertModal
        isOpen={deleteTarget !== null}
        onClose={() => setDeleteTarget(null)}
        onConfirm={handleConfirmDelete}
        loading={deleteVariable.isPending}
        title={`Delete "${deleteTarget?.key}"?`}
        description='New conversations will stop getting this default seeded into their state. This cannot be undone.'
        confirmLabel='Delete'
      />
    </>
  );
}
