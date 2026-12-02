'use client';

import { Icons } from '@/components/icons';
import { ServiceIcon } from '@/components/icons/type-icons';
import { envRole } from '@/features/platform/environments/lib/pipeline';
import { cn } from '@/lib/utils';
import { anyVariable, countRefs, type Column, type Row } from '../lib/matrix';
import { Tag, TypeBadge } from './variable-badges';
import { ValueCell } from './variable-value-cell';

/** The matrix's header row: pinned Key column, one column per environment, "Used by". */
export function MatrixHeaderRow({ columns, gridCols }: { columns: Column[]; gridCols: string }) {
  return (
    <div
      role='row'
      className='bg-surface-subtle grid items-stretch'
      style={{ gridTemplateColumns: gridCols }}
    >
      <div
        role='columnheader'
        className='ap-eyebrow bg-surface-subtle border-surface-sunken sticky left-0 z-10 border-r px-5 py-[11px]'
      >
        Key
      </div>
      {columns.map((c) => (
        <div
          key={c.id}
          role='columnheader'
          className={cn(
            'flex min-w-0 items-center gap-1.5 px-3 py-[11px] font-mono text-xs',
            c.isCurrent
              ? 'text-ink after:bg-ink relative font-medium after:absolute after:inset-x-0 after:bottom-0 after:h-0.5'
              : 'text-ink-2'
          )}
        >
          <span
            className={cn(
              'size-[7px] shrink-0 rounded-full',
              c.isCurrent
                ? 'bg-ink'
                : c.env && envRole(c.env, null) === 'feature'
                  ? 'bg-brand'
                  : 'bg-ink-5'
            )}
          />
          <span className='min-w-0 break-words'>{c.env?.name ?? 'this environment'}</span>
        </div>
      ))}
      <div role='columnheader' className='ap-eyebrow px-3 py-[11px]'>
        Used by
      </div>
    </div>
  );
}

/**
 * One key of the matrix: key (with its declared type badge, secret lock and description as muted
 * secondary text), one value cell per environment, and the "Used by" counts. A focusable,
 * clickable table row (was a <button>, which hid the row/cell structure from screen readers);
 * Enter/Space toggle the detail panel.
 */
export function MatrixRow({
  row,
  columns,
  gridCols,
  isSelected,
  onToggle,
  currentEnvName,
  comparing,
  allLoaded
}: {
  row: Row;
  columns: Column[];
  gridCols: string;
  isSelected: boolean;
  onToggle: () => void;
  currentEnvName: string;
  comparing: boolean;
  allLoaded: boolean;
}) {
  const anyVar = anyVariable(row);
  const someOtherDiffers = columns.some((c) => {
    const v = row.byEnv.get(c.id);
    return !c.isCurrent && v && row.current && !v.isSecret && v.value !== row.current.value;
  });
  const { agents: agentCount, tools: toolCount } = countRefs(row.refs);
  const cell = cn(
    'border-surface-sunken flex min-w-0 items-center border-t py-3.5',
    isSelected ? 'bg-primary-softer' : 'group-hover:bg-surface-subtle'
  );
  const description = anyVar?.description;

  return (
    <div
      role='row'
      tabIndex={0}
      aria-expanded={isSelected}
      onClick={onToggle}
      onKeyDown={(e) => {
        if (e.target !== e.currentTarget) return;
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onToggle();
        }
      }}
      className='group focus-visible:ring-focus-ring grid w-full cursor-pointer text-left outline-none focus-visible:ring-3 focus-visible:ring-inset'
      style={{ gridTemplateColumns: gridCols }}
    >
      <div
        role='cell'
        className={cn(
          cell,
          // Pinned while the environment columns scroll sideways; needs an opaque bg.
          'border-r-surface-sunken sticky left-0 z-10 flex-col items-start justify-center gap-[3px] border-r px-5',
          isSelected ? 'bg-primary-softer' : 'bg-card group-hover:bg-surface-subtle',
          isSelected &&
            'before:bg-primary before:absolute before:inset-y-0 before:left-0 before:w-[3px]'
        )}
      >
        <div className='text-ink flex max-w-full items-center gap-1.5 font-mono text-meta font-medium'>
          <ServiceIcon name={row.key} size={14} />
          <span className='truncate'>{row.key}</span>
          {anyVar?.isSecret && <Icons.lock size={15} className='text-ink-4 shrink-0' />}
        </div>
        <div className='flex max-w-full items-center gap-1.5'>
          <TypeBadge variable={anyVar} />
          {anyVar?.isSecret && <Tag tone='neutral'>secret</Tag>}
        </div>
        {description && (
          <div className='text-ink-4 max-w-full truncate text-label' title={description}>
            {description}
          </div>
        )}
      </div>
      {columns.map((c) => (
        <div key={c.id} role='cell' className={cn(cell, 'px-3')}>
          <ValueCell
            variable={row.byEnv.get(c.id)}
            column={c}
            row={row}
            currentEnvName={currentEnvName}
            someOtherDiffers={!!someOtherDiffers}
            comparing={comparing}
            allLoaded={allLoaded}
          />
        </div>
      ))}
      <div role='cell' className={cn(cell, 'text-ink-2 gap-1 px-3')}>
        {agentCount > 0 && (
          <>
            <Icons.accountTree size={16} className='text-brand shrink-0' />
            <span className='truncate'>
              {agentCount} agent{agentCount === 1 ? '' : 's'}
            </span>
          </>
        )}
        {toolCount > 0 && (
          <>
            <Icons.http
              size={16}
              className={cn('text-primary shrink-0', agentCount > 0 && 'ml-1.5')}
            />
            <span className='truncate'>
              {toolCount} tool{toolCount === 1 ? '' : 's'}
            </span>
          </>
        )}
        {agentCount + toolCount === 0 && <span className='text-ink-5'>Unused</span>}
      </div>
    </div>
  );
}
