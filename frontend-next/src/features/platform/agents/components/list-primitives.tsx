'use client';

/**
 * Small presentational pieces shared by this group's 2026-11-redesign list pages (agents list,
 * tools list, agent editor, subagent detail) — kept here, inside the agents feature, rather
 * than in `components/platform/**` (shared, owned elsewhere). Pure presentation; no data fetching.
 */
import * as React from 'react';
import { Dropdown, Input } from 'antd';
import type { MenuProps } from 'antd';
import { formatDistanceToNowStrict } from 'date-fns';
import { Icons } from '@/components/icons';
import { SYNC_STATUS_LABEL } from '@/components/platform/status-colors';
import { cn } from '@/lib/utils';
import type { SyncStatus } from '@/types/platform';

/** Published = success, Draft = neutral, Conflict = danger — the design's status-pill mapping. */
export function SyncStatusPill({ status }: { status: SyncStatus }) {
  if (status === 'CLEAN') {
    return (
      <StatusChip tone='success' icon={<Icons.circleCheck size={14} />}>
        {SYNC_STATUS_LABEL.CLEAN}
      </StatusChip>
    );
  }
  if (status === 'CONFLICT') {
    return (
      <StatusChip tone='danger' icon={<Icons.alertCircle size={14} />}>
        {SYNC_STATUS_LABEL.CONFLICT}
      </StatusChip>
    );
  }
  return (
    <StatusChip tone='neutral' icon={<Icons.edit size={14} />}>
      {SYNC_STATUS_LABEL.DIRTY}
    </StatusChip>
  );
}

/** "31m ago" / "Just now" — only ever fed a real server timestamp (`updatedAt`/`startedAt`). */
export function relativeTime(iso: string | null | undefined): string | null {
  if (!iso) return null;
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return null;
  if (Date.now() - date.getTime() < 45_000) return 'Just now';
  return `${formatDistanceToNowStrict(date)
    .replace(/ seconds?/, 's')
    .replace(/ minutes?/, 'm')
    .replace(/ hours?/, 'h')
    .replace(/ days?/, 'd')
    .replace(/ months?/, 'mo')
    .replace(/ years?/, 'y')} ago`;
}

/** The design's 34px search field at the head of a list's filter row. */
export function ListSearch({
  value,
  onChange,
  placeholder
}: {
  value: string;
  onChange: (value: string) => void;
  placeholder: string;
}) {
  return (
    <Input
      allowClear
      value={value}
      onChange={(e) => onChange(e.target.value)}
      placeholder={placeholder}
      prefix={<Icons.search size={17} className='text-ink-5' />}
      className='text-body [&_.ant-input-prefix]:me-0 [&_input::placeholder]:text-ink-5'
      style={{ width: 280, height: 34, paddingInline: 10, gap: 8, borderRadius: 'var(--radius-button)' }}
    />
  );
}

/** "Status: All" style filter button — a single-select menu behind a bordered pill button. */
export function FilterMenuButton<T extends string>({
  label,
  icon,
  value,
  options,
  onChange
}: {
  label: string;
  icon?: React.ReactNode;
  value: T | null;
  options: { value: T; label: string }[];
  onChange: (value: T | null) => void;
}) {
  const items: MenuProps['items'] = [
    { key: '__all', label: 'All' },
    ...options.map((o) => ({ key: o.value, label: o.label }))
  ];
  const current = options.find((o) => o.value === value)?.label ?? 'All';
  return (
    <Dropdown
      trigger={['click']}
      menu={{
        items,
        selectable: true,
        selectedKeys: [value ?? '__all'],
        onClick: ({ key }) => onChange(key === '__all' ? null : (key as T))
      }}
    >
      <button
        type='button'
        className={cn(
          'border-border bg-card text-ink-2 hover:border-border-strong inline-flex h-9 items-center gap-1.5 rounded-button border px-3 text-body transition-colors',
          value && 'border-primary-border bg-primary-softer text-primary-text'
        )}
      >
        {icon}
        {label}: {current}
      </button>
    </Dropdown>
  );
}

/** Segmented pill group used inline in a filter row (tools list "All 3 · HTTP 1 · MCP 1"). */
export function InlineSegments<T extends string>({
  value,
  options,
  onChange
}: {
  value: T;
  options: { value: T; label: React.ReactNode; count?: number }[];
  onChange: (value: T) => void;
}) {
  return (
    <div className='bg-surface-sunken inline-flex items-center gap-0.5 rounded-input p-[3px] text-body'>
      {options.map((o) => (
        <button
          key={o.value}
          type='button'
          onClick={() => onChange(o.value)}
          className={cn(
            'inline-flex items-center gap-1 rounded-nav px-3 py-1 transition-colors',
            o.value === value ? 'bg-card text-ink shadow-sm font-medium' : 'text-ink-3 hover:text-ink'
          )}
        >
          {o.label}
          {o.count != null && <span>{o.count}</span>}
        </button>
      ))}
    </div>
  );
}

/**
 * The design's list table (agents / tools lists): a white 12px-radius bordered surface holding a CSS
 * grid — 11px uppercase eyebrow header row on `surface-subtle`, then rows separated by a
 * `surface-sunken` hairline. The first column carries the 20px side padding (it holds the icon tile
 * + name), the others sit flush, exactly like the markup. Hand-rolled instead of antd `Table` so the
 * column tracks (`1.6fr 1fr …`) and paddings match the canvas 1:1.
 *
 * Responsive: below `minWidth` the grid scrolls horizontally inside the card, with the first
 * (name) column sticky so rows stay identifiable.
 */
export interface GridColumn<T> {
  key: string;
  title?: React.ReactNode;
  /** CSS grid track, e.g. `1.6fr` or `120px`. */
  track: string;
  render: (row: T) => React.ReactNode;
}

export function GridTable<T>({
  columns,
  rows,
  rowKey,
  empty,
  minWidth = 760
}: {
  columns: GridColumn<T>[];
  rows: T[];
  rowKey: (row: T) => string;
  empty?: React.ReactNode;
  /** Below this width (px) the table scrolls horizontally inside its card. */
  minWidth?: number;
}) {
  const template = columns.map((c) => c.track).join(' ');
  return (
    <div className='bg-card border-border relative overflow-x-auto rounded-card border'>
      <div className='grid items-center text-body' style={{ gridTemplateColumns: template, minWidth }}>
        {columns.map((c, i) => (
          <div
            key={c.key}
            className={cn(
              'bg-surface-subtle text-ink-5 self-stretch py-[11px] text-caption font-medium tracking-eyebrow uppercase',
              i === 0 && 'sticky left-0 z-[1] px-5'
            )}
          >
            {c.title}
          </div>
        ))}
        {rows.map((row) =>
          columns.map((c, i) => (
            <div
              key={`${rowKey(row)}:${c.key}`}
              className={cn(
                'border-surface-sunken flex h-full min-w-0 items-center border-t',
                i === 0 && 'bg-card sticky left-0 z-[1] px-5 py-3.5'
              )}
            >
              {c.render(row)}
            </div>
          ))
        )}
      </div>
      {rows.length === 0 && empty}
    </div>
  );
}

/** Small rounded status chip with the design's exact 12px / 2px 8px / gap 5px proportions. */
export function StatusChip({
  tone,
  icon,
  children
}: {
  tone: 'success' | 'neutral' | 'danger' | 'warning' | 'primary';
  icon?: React.ReactNode;
  children: React.ReactNode;
}) {
  const tones = {
    success: 'bg-success-soft text-success-text',
    neutral: 'bg-surface-sunken text-ink-2',
    danger: 'bg-danger-soft text-danger-text',
    warning: 'bg-warning-soft text-warning-text',
    primary: 'bg-primary-soft text-primary-text'
  } as const;
  return (
    <span
      className={cn(
        'inline-flex items-center gap-[5px] rounded-full px-2 py-0.5 text-xs whitespace-nowrap',
        tones[tone]
      )}
    >
      {icon}
      {children}
    </span>
  );
}

/**
 * The agent editor / subagent detail cards: white 12px-radius bordered card, optional header row (14px
 * / 500 title, 13px link actions on the right, 14px 20px padding, hairline divider), body padded
 * 14px 20px unless `flush`. `headerless` renders the Model card's divider-less header inline with
 * the body (18px 20px padding, 12px gap).
 */
export function PanelCard({
  title,
  action,
  children,
  className,
  bodyClassName,
  flush = false,
  inlineHeader = false
}: {
  title?: React.ReactNode;
  action?: React.ReactNode;
  children?: React.ReactNode;
  className?: string;
  bodyClassName?: string;
  flush?: boolean;
  /** Header sits inside the padded body with no divider (the agent editor's Model card). */
  inlineHeader?: boolean;
}) {
  if (inlineHeader) {
    return (
      <section
        className={cn(
          'bg-card border-border flex min-w-0 flex-col gap-3 rounded-card border px-5 py-[18px]',
          className
        )}
      >
        <header className='flex items-center justify-between gap-3'>
          <h3 className='text-ink text-sm font-medium'>{title}</h3>
          {action && <div className='flex shrink-0 items-center gap-3 text-body'>{action}</div>}
        </header>
        <div className={cn('min-w-0', bodyClassName)}>{children}</div>
      </section>
    );
  }
  return (
    <section className={cn('bg-card border-border flex min-w-0 flex-col rounded-card border', className)}>
      {(title || action) && (
        <header className='border-surface-sunken flex items-center justify-between gap-3 border-b px-5 py-3.5'>
          <h3 className='text-ink truncate text-sm font-medium'>{title}</h3>
          {action && <div className='flex shrink-0 items-center gap-3 text-body'>{action}</div>}
        </header>
      )}
      <div className={cn('min-w-0 flex-1', !flush && 'px-5 py-3.5', bodyClassName)}>{children}</div>
    </section>
  );
}

/** Plain design link (primary color, regular weight, underline on hover). */
export function TextLink({
  children,
  onClick,
  href,
  disabled,
  className
}: {
  children: React.ReactNode;
  onClick?: () => void;
  href?: string;
  disabled?: boolean;
  className?: string;
}) {
  const cls = cn(
    'text-primary hover:text-primary-hover inline-flex items-center gap-1 hover:underline',
    disabled && 'pointer-events-none opacity-50',
    className
  );
  if (href) {
    return (
      <a href={href} className={cls}>
        {children}
      </a>
    );
  }
  return (
    <button type='button' onClick={onClick} disabled={disabled} className={cls}>
      {children}
    </button>
  );
}

