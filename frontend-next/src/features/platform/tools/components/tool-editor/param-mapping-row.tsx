'use client';

import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import * as React from 'react';
import type { ToolParamBindingFormValue, ToolParamRow } from '../../schemas/tool';

/** Per-source chrome for the mapping row's left card. */
const SOURCE_CARD: Record<
  ToolParamBindingFormValue['source'],
  { border: string; line: string; text: string; icon: (cls: string) => React.ReactNode }
> = {
  AGENT: {
    border: 'border-brand',
    line: 'bg-brand',
    text: 'text-brand',
    icon: (c) => <Icons.agents size={20} className={c} />
  },
  STATE: {
    border: 'border-primary',
    line: 'bg-primary',
    text: 'text-primary',
    icon: (c) => <Icons.database size={20} className={c} />
  },
  GLOBAL: {
    border: 'border-ink-3',
    line: 'bg-ink-3',
    text: 'text-ink-2',
    icon: (c) => <Icons.braces size={20} className={c} />
  },
  SECRET: {
    border: 'border-ink-3',
    line: 'bg-ink-3',
    text: 'text-ink-2',
    icon: (c) => <Icons.lock size={20} className={c} />
  },
  SYSTEM: {
    border: 'border-ink-3',
    line: 'bg-ink-3',
    text: 'text-ink-2',
    icon: (c) => <Icons.clock size={20} className={c} />
  }
};

/**
 * One parameter as the design's visual mapping: where the value comes from (source card) →
 * arrow → the parameter itself (mono name, type / required chips, description, "Hidden from model"
 * when the platform fills it). The "…" button opens the row's editor underneath.
 */
export function ParamMappingRow({
  row,
  binding,
  editing,
  onToggleEdit
}: {
  row: ToolParamRow;
  binding: ToolParamBindingFormValue;
  editing: boolean;
  onToggleEdit: () => void;
}) {
  const chrome = SOURCE_CARD[binding.source] ?? SOURCE_CARD.AGENT;
  const title =
    binding.source === 'AGENT' ? (
      'Agent decides'
    ) : (
      <>
        {binding.source === 'STATE'
          ? 'State'
          : binding.source === 'SECRET'
            ? 'Secret'
            : binding.source === 'SYSTEM'
              ? 'System'
              : 'Variable'}{' '}
        ·{' '}
        <span className='font-mono font-medium'>
          {binding.source === 'STATE'
            ? binding.stateKey || '…'
            : binding.source === 'SYSTEM'
              ? binding.systemKey || '…'
              : binding.varKey || '…'}
        </span>
      </>
    );
  const subtitle =
    binding.source === 'AGENT'
      ? "Extracted from the user's message"
      : binding.source === 'STATE'
        ? binding.fallback
          ? `Falls back to "${binding.fallback}"`
          : "Falls back to the model's own argument"
        : binding.source === 'SECRET'
          ? 'Never shown to the model'
          : binding.source === 'SYSTEM'
            ? 'Computed fresh for every call'
            : 'Fixed per environment';
  return (
    <div className='grid grid-cols-[300px_60px_minmax(0,1fr)] items-center'>
      <div
        className={cn(
          'bg-card flex items-center gap-2.5 rounded-tile border-(length:--border-width-thick) px-3.5 py-3',
          chrome.border
        )}
      >
        {chrome.icon(cn('shrink-0', chrome.text))}
        <div className='flex min-w-0 flex-col gap-0.5'>
          <div className='text-ink truncate text-body-lg font-semibold'>{title}</div>
          <div className='text-ink-3 truncate text-xs'>{subtitle}</div>
        </div>
      </div>
      <div className={cn('relative h-0.5', chrome.line)}>
        <Icons.chevronRight
          size={20}
          className={cn('absolute -top-[9px] -right-1.5', chrome.text)}
        />
      </div>
      <div className='border-border-strong bg-card flex min-w-0 items-center gap-3.5 rounded-tile border px-4 py-3'>
        <div className='flex min-w-0 flex-1 flex-col gap-[3px]'>
          <div className='flex items-center gap-2'>
            <span className='text-ink truncate font-mono text-sm font-semibold'>
              {row.name.trim() || 'unnamed'}
            </span>
            <span className='bg-surface-sunken text-ink-2 rounded-tag px-1.5 py-px text-caption'>
              {row.type}
            </span>
            <span
              className={cn(
                'rounded-tag px-1.5 py-px text-caption',
                row.required ? 'bg-brand-soft text-brand-text' : 'bg-surface-sunken text-ink-2'
              )}
            >
              {row.required ? 'required' : 'optional'}
            </span>
          </div>
          <div className='text-ink-3 truncate text-meta'>
            {row.description || 'No description.'}
          </div>
        </div>
        {binding.source !== 'AGENT' && (
          <span className='text-ink-4 flex shrink-0 items-center gap-1 text-label'>
            <Icons.eyeOff size={14} />
            Hidden from model
          </span>
        )}
        <button
          type='button'
          onClick={onToggleEdit}
          aria-label={editing ? `Close editor for ${row.name}` : `Edit ${row.name}`}
          aria-expanded={editing}
          className='text-ink-4 hover:text-ink flex shrink-0 transition-colors'
        >
          {editing ? <Icons.chevronUp size={18} /> : <Icons.moreHorizontal size={18} />}
        </button>
      </div>
    </div>
  );
}
