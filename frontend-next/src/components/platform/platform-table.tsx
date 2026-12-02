'use client';

// Shared list-table shell for `(platform)/orgs/**` — codifies the Card/FilterBar/Table/Empty
// composition every list page (`tools-table.tsx`, `agents-list-view.tsx`, `audit-log-table.tsx`, …)
// was independently hand-rolling: a Card wrapper (or none, for tables already inside one), an
// optional filter row above the table, standardized pagination (`false` by default — matches most
// env-scoped lists, which are small; pass `standardPagination(noun)` for the few genuinely large,
// server- or client-paginated lists), and a two-variant Empty state (nothing at all yet, vs. filters
// matched nothing) built from the exact `Empty image={Empty.PRESENTED_IMAGE_SIMPLE}` +
// `Space orientation='vertical' size={4}` shape every table repeated inline. A thin wrapper, not a
// rewrite — antd's own `Table`/`Card` still do all the real work; this only standardizes how they're
// composed, so columns/data/row logic stay exactly as each table already defines them.

import { Card, Empty, Space, Table, Typography } from 'antd';
import type { TableProps } from 'antd';

const { Text } = Typography;

export type PlatformTableEmptyState = {
  title: string;
  description?: React.ReactNode;
  /** Rendered below the description — e.g. a "Create one" drawer trigger. */
  action?: React.ReactNode;
};

/** `{pageSize: 20, showTotal}` — the one real pagination shape used across the few large lists (audit log, tool-call history, conversations). */
export function standardPagination(noun: string): NonNullable<TableProps<object>['pagination']> {
  return {
    pageSize: 20,
    showTotal: (total) => `${total} ${noun}${total === 1 ? '' : 's'}`
  };
}

function EmptyBlock({ state }: { state: PlatformTableEmptyState }) {
  return (
    <Empty
      image={Empty.PRESENTED_IMAGE_SIMPLE}
      description={
        <Space orientation='vertical' size={4}>
          <Text strong>{state.title}</Text>
          {state.description && <Text type='secondary'>{state.description}</Text>}
        </Space>
      }
    >
      {state.action}
    </Empty>
  );
}

export function PlatformTable<T extends object>({
  card = false,
  cardTitle,
  cardExtra,
  filters,
  emptyState,
  filteredEmptyState,
  hasActiveFilters = false,
  pagination = false,
  size,
  scroll,
  framed = false,
  ...tableProps
}: {
  /** 2026-11 redesign: wrap the bare table in the design's white 12px-radius bordered surface
   * without a Card header. Use when the table sits directly on the page. */
  framed?: boolean;
  /** Wrap the filters+table in a `Card` (`styles={{body:{padding:0}}}`, filters get their own padded row). Most tables already sit inside a page-level Card/section and want `false` (the default). */
  card?: boolean;
  cardTitle?: React.ReactNode;
  cardExtra?: React.ReactNode;
  /** A `<FilterBar .../>` (or any custom filter row) rendered above the table. */
  filters?: React.ReactNode;
  /** Shown when the underlying dataset itself is empty (no `filters`/`hasActiveFilters` involved). */
  emptyState?: PlatformTableEmptyState;
  /** Shown instead of `emptyState` when `hasActiveFilters` is true and the filtered result is empty. */
  filteredEmptyState?: PlatformTableEmptyState;
  /** Whether an active search/filter is currently narrowing `dataSource` — picks which empty state to show. */
  hasActiveFilters?: boolean;
} & Omit<TableProps<T>, 'pagination'> & { pagination?: TableProps<T>['pagination'] | false }) {
  const emptyText =
    hasActiveFilters && filteredEmptyState ? (
      <EmptyBlock state={filteredEmptyState} />
    ) : emptyState ? (
      <EmptyBlock state={emptyState} />
    ) : undefined;

  const table = (
    <Table<T>
      pagination={pagination}
      size={size}
      // Default: wide tables scroll horizontally inside their card on narrow viewports instead of
      // squeezing/clipping columns (`max-content` keeps auto layout; antd adds `min-width:100%`, so
      // desktop widths render exactly as before).
      scroll={scroll ?? { x: 'max-content' }}
      locale={emptyText ? { emptyText } : undefined}
      {...tableProps}
    />
  );

  if (!card) {
    const body = framed ? (
      <div className='bg-card border-border overflow-hidden rounded-card border [&_.ant-table]:bg-transparent [&_.ant-table-tbody>tr:last-child>td]:border-b-0'>
        {table}
      </div>
    ) : (
      table
    );
    return filters ? (
      <Space orientation='vertical' size={16} style={{ display: 'flex' }}>
        {filters}
        {body}
      </Space>
    ) : (
      body
    );
  }

  return (
    <Card title={cardTitle} extra={cardExtra} styles={{ body: { padding: 0 } }}>
      {filters && <div style={{ padding: '16px 16px 0' }}>{filters}</div>}
      {table}
    </Card>
  );
}
