'use client';

/** Function editor header band: tile, name, sync status, delete action, Definition | Runs tabs. */
import * as React from 'react';
import { Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { Mono } from '@/components/platform/ds';
import { SyncStatusPill } from '@/features/platform/agents/components/list-primitives';
import { cn } from '@/lib/utils';
import type { FunctionDto } from '@/types/platform';
import type { FunctionForm } from '../../lib/definition';
import { FunctionTile } from '../functions-table';
import type { EditorTab } from './shared';

export function FunctionEditorHeader({
  form,
  fn,
  isCreate,
  tab,
  onTab,
  onDelete
}: {
  form: FunctionForm;
  fn: FunctionDto | undefined;
  isCreate: boolean;
  tab: EditorTab;
  onTab: (tab: EditorTab) => void;
  onDelete: () => void;
}) {
  const title = form.name.trim() || form.slug.trim() || (isCreate ? 'New function' : fn?.slug);
  const tabs: { key: EditorTab; label: string; icon: React.ReactNode }[] = [
    { key: 'definition', label: 'Definition', icon: <Icons.code size={17} /> },
    ...(isCreate
      ? []
      : [{ key: 'runs' as const, label: 'Runs', icon: <Icons.history size={17} /> }])
  ];

  return (
    // White header band with tabs — bleeds to the PageContainer gutters (same as the tool editor).
    <div className='bg-card border-border -mx-4 -mt-6 mb-6 flex flex-col gap-4 border-b px-4 pt-[22px] md:-mx-8 md:-mt-7 md:px-8'>
      <div className='flex flex-wrap items-center gap-3.5'>
        <FunctionTile size={44} />
        <div className='flex min-w-0 flex-1 flex-col gap-1'>
          <div className='flex min-w-0 flex-wrap items-center gap-2.5'>
            <h2 className='text-ink truncate text-2xl font-semibold tracking-tight'>{title}</h2>
            {fn && <SyncStatusPill status={fn.syncStatus} />}
            {isCreate && <SyncStatusPill status='DIRTY' />}
          </div>
          <p className='text-ink-3 flex min-w-0 items-center gap-2 text-body'>
            {form.slug && form.name && <Mono className='text-ink-4 shrink-0'>{form.slug}</Mono>}
            <span className='truncate'>
              {form.description ||
                (isCreate ? 'A deterministic pipeline of steps.' : 'No description.')}
            </span>
          </p>
        </div>
        {!isCreate && (
          <Tooltip title='Delete function'>
            <button
              type='button'
              onClick={onDelete}
              aria-label='Delete function'
              className='border-border-strong bg-card text-danger-text hover:border-danger-border inline-flex h-[34px] items-center rounded-button border px-2.5 transition-colors'
            >
              <Icons.trash size={17} />
            </button>
          </Tooltip>
        )}
      </div>
      <nav className='text-ink-3 flex items-center gap-6 text-body max-lg:overflow-x-auto max-lg:[scrollbar-width:none]'>
        {tabs.map((t) => (
          <button
            key={t.key}
            type='button'
            onClick={() => onTab(t.key)}
            aria-current={tab === t.key ? 'page' : undefined}
            className={cn(
              '-mb-px flex shrink-0 items-center gap-1.5 border-b-2 pb-[14px] whitespace-nowrap transition-colors',
              tab === t.key
                ? 'border-primary text-ink font-medium [&_svg]:text-primary'
                : 'hover:text-ink border-transparent'
            )}
          >
            {t.icon}
            {t.label}
          </button>
        ))}
      </nav>
    </div>
  );
}
