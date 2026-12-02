'use client';

import { type RefObject } from 'react';
import { Empty } from '@lobehub/ui';
import { Segmented } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { JsonDark } from '@/features/platform/conversations/components/conversation-ui';
import { errorSummary } from '@/features/platform/conversations/lib/format';
import type { DebugEventCategory, DebugLogEntry } from './chat-window-types';

const CATEGORY_TONE: Record<DebugEventCategory, string> = {
  LIFECYCLE: 'bg-surface-sunken text-ink-3',
  TOOL_CALL: 'bg-primary-soft text-primary-text',
  DELEGATION: 'bg-warning-soft text-warning-text',
  ROUTING: 'bg-brand-soft text-brand-text',
  MESSAGE: 'bg-success-soft text-success-text',
  ERROR: 'bg-danger-soft text-danger-text'
};

const CATEGORY_LABEL: Record<DebugEventCategory, string> = {
  LIFECYCLE: 'Lifecycle',
  TOOL_CALL: 'Tool calls',
  DELEGATION: 'Delegations',
  ROUTING: 'Routing',
  MESSAGE: 'Messages',
  ERROR: 'Errors'
};

function formatTimestamp(ms: number): string {
  const d = new Date(ms);
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  const ss = String(d.getSeconds()).padStart(2, '0');
  const mmm = String(d.getMilliseconds()).padStart(3, '0');
  return `${hh}:${mm}:${ss}.${mmm}`;
}
export function DebugEventsPanel({
  log,
  categoryFilter,
  onCategoryFilterChange,
  expandedIds,
  onToggleExpanded,
  listRef
}: {
  log: DebugLogEntry[];
  categoryFilter: 'ALL' | DebugEventCategory;
  onCategoryFilterChange: (value: 'ALL' | DebugEventCategory) => void;
  expandedIds: Set<string>;
  onToggleExpanded: (id: string) => void;
  listRef: RefObject<HTMLDivElement | null>;
}) {
  const categories: DebugEventCategory[] = ['LIFECYCLE', 'TOOL_CALL', 'DELEGATION', 'ROUTING', 'MESSAGE', 'ERROR'];
  const counts = categories.reduce<Record<DebugEventCategory, number>>(
    (acc, c) => {
      acc[c] = log.filter((e) => e.category === c).length;
      return acc;
    },
    { LIFECYCLE: 0, TOOL_CALL: 0, DELEGATION: 0, ROUTING: 0, MESSAGE: 0, ERROR: 0 }
  );
  const filtered = categoryFilter === 'ALL' ? log : log.filter((e) => e.category === categoryFilter);

  return (
    <div className='flex h-full flex-col'>
      <div className='border-border border-b px-4 py-2.5'>
        <Segmented
          size='small'
          value={categoryFilter}
          onChange={(value) => onCategoryFilterChange(value as 'ALL' | DebugEventCategory)}
          options={[
            { label: `All (${log.length})`, value: 'ALL' },
            ...categories.map((c) => ({ label: `${CATEGORY_LABEL[c]} (${counts[c]})`, value: c }))
          ]}
        />
        <div className='text-ink-4 mt-1.5 text-xs'>
          {filtered.length} out of {log.length}
        </div>
      </div>

      <div ref={listRef} className='bg-surface-subtle flex-1 overflow-auto p-3'>
        {filtered.length === 0 ? (
          <Empty description='No debug events yet.' />
        ) : (
          <div className='flex flex-col gap-1.5'>
            {filtered.map((entry) => (
              <DebugEventRow
                key={entry.id}
                entry={entry}
                expanded={expandedIds.has(entry.id)}
                onToggle={() => onToggleExpanded(entry.id)}
              />
            ))}
          </div>
        )}
      </div>
    </div>
  );
}

function DebugEventRow({ entry, expanded, onToggle }: { entry: DebugLogEntry; expanded: boolean; onToggle: () => void }) {
  return (
    <div className='border-border bg-card overflow-hidden rounded-md border'>
      <button
        type='button'
        onClick={onToggle}
        className='hover:bg-hover-wash flex w-full items-center gap-2 px-2.5 py-2 text-left text-body'
      >
        {expanded ? (
          <Icons.chevronDown size={14} className='text-ink-4 shrink-0' />
        ) : (
          <Icons.chevronRight size={14} className='text-ink-4 shrink-0' />
        )}
        <span className='text-ink-5 shrink-0 font-mono text-caption'>{formatTimestamp(entry.timestamp)}</span>
        <span className={cn('shrink-0 rounded-xs px-1.5 py-px font-mono text-2xs', CATEGORY_TONE[entry.category])}>
          {entry.category}
        </span>
        <span className={cn('truncate', entry.category === 'ERROR' ? 'text-danger-text' : 'text-ink')}>
          {entry.category === 'ERROR' ? errorSummary(entry.summary) : entry.summary}
        </span>
      </button>
      {expanded && entry.payload !== undefined && (
        <JsonDark value={entry.payload} className='rounded-none' maxHeight={280} />
      )}
    </div>
  );
}
