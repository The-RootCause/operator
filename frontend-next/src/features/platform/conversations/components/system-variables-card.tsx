'use client';

/**
 * Read-only "System variables" card: the `system.*` namespace exactly as the platform computes it
 * right now for this conversation (`GET /api/v1/conversations/{id}/system-variables`), plus the
 * conversation clock (wall clock or a replay pin set at creation). Nothing here is editable — the
 * values are computed per message / tool call / function run and never stored in state.
 */
import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Modal, Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { Eyebrow, Pill, SectionCard } from '@/components/platform/ds';
import { describeClock, formatSystemValue, SYSTEM_VARIABLES } from '@/lib/system-variables';
import { conversationSystemVariablesQueryOptions } from '../api/queries';

export function SystemVariablesCard({ conversationId }: { conversationId: string }) {
  const { data, isLoading, isError, refetch, isFetching } = useQuery(
    conversationSystemVariablesQueryOptions(conversationId)
  );

  return (
    <SectionCard
      title='System variables'
      description='Read-only. Recomputed for every message, tool call and function run.'
      action={
        <button
          type='button'
          onClick={() => void refetch()}
          disabled={isFetching}
          className='text-primary hover:text-primary-hover inline-flex items-center gap-1 text-meta font-medium disabled:opacity-60'
        >
          <Icons.refresh size={15} />
          Refresh
        </button>
      }
    >
      {isLoading ? (
        <Skeleton active paragraph={{ rows: 6 }} title={false} />
      ) : isError || !data ? (
        <p className='text-ink-4 m-0 text-meta'>Couldn&apos;t load the system variables.</p>
      ) : (
        <div className='flex flex-col gap-4'>
          <div className='flex flex-col gap-1.5'>
            <Eyebrow>Clock</Eyebrow>
            <div className='flex flex-wrap items-center gap-2 text-meta'>
              <Icons.clock size={16} className='text-ink-4' />
              <span className='text-ink min-w-0 break-words'>{describeClock(data.clock)}</span>
              {data.clock.pinned && (
                <Pill>{data.clock.mode === 'frozen' ? 'frozen' : 'pinned'}</Pill>
              )}
            </div>
            {data.clock.pinned && (
              <div className='text-ink-4 font-mono text-caption break-all'>
                wall clock {data.clock.wallNow}
              </div>
            )}
          </div>
          <div className='flex flex-col gap-1.5'>
            <Eyebrow>Values</Eyebrow>
            <dl className='m-0 flex flex-col gap-1 font-mono text-xs'>
              {SYSTEM_VARIABLES.map((v) => (
                <div
                  key={v.name}
                  className='bg-surface-sunken flex flex-col gap-0.5 rounded-nav px-2 py-1.5 sm:flex-row sm:gap-3'
                  title={v.description}
                >
                  <dt className='text-ink-3 shrink-0 sm:w-40'>system.{v.name}</dt>
                  <dd className='text-ink m-0 min-w-0 break-all sm:ml-auto sm:text-right'>
                    {formatSystemValue(data.values[v.name])}
                  </dd>
                </div>
              ))}
            </dl>
          </div>
        </div>
      )}
    </SectionCard>
  );
}

/** Header button that opens the card in a dialog (keeps the transcript layout untouched). */
export function SystemVariablesButton({ conversationId }: { conversationId: string }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button
        type='button'
        onClick={() => setOpen(true)}
        className='border-border-strong text-ink hover:bg-surface-subtle flex h-8 shrink-0 items-center gap-1.5 rounded-button border px-3 text-meta font-medium whitespace-nowrap'
      >
        <Icons.clock size={16} />
        System variables
      </button>
      <Modal
        open={open}
        onCancel={() => setOpen(false)}
        footer={null}
        title={null}
        width={560}
        destroyOnHidden
      >
        <div className='pt-6'>
          {open && <SystemVariablesCard conversationId={conversationId} />}
        </div>
      </Modal>
    </>
  );
}
