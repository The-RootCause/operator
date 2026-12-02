'use client';

// Thin wrapper around TanStack Table's `useReactTable`, matching the standard shadcn/tablecn
// "data table" pattern (see `frontend-next/src/types/data-table.ts`, `lib/data-table.ts`,
// `lib/parsers.ts` — the vendored utility layer this hook builds on, never wired up before this
// pass).
//
// Two modes:
// - Client-side (default, no `manual` option) — full dataset loaded up front (small platform
//   lists), sort/filter/pagination all handled by TanStack's own row models, sorting
//   URL-persisted here via `getSortingStateParser`. This is the Agents list's shape.
// - Manual/server-side (`manual` option present) — for pages that already fetch already-paginated/
//   sorted/filtered data via their own `useSuspenseQuery` + `useQueryStates` (e.g.
//   `conversations-list-view.tsx`/`tool-call-history-view.tsx`), the CALLER owns sorting/pagination
//   state and URL persistence entirely; this hook just wires TanStack's `manualPagination`/
//   `manualSorting` flags and passes the caller's state/handlers straight through. Client-side
//   filtering/global-search is skipped in this mode (the server already filtered `data`).
//
// `useQueryState` is always called (never behind a branch) to keep hook-call order stable across
// renders — its value/setter are simply unused when `manual` is provided.

import { useState } from 'react';
import {
  getCoreRowModel,
  getExpandedRowModel,
  getFacetedRowModel,
  getFacetedUniqueValues,
  getFilteredRowModel,
  getPaginationRowModel,
  getSortedRowModel,
  useReactTable,
  type ColumnDef,
  type ColumnFiltersState,
  type ExpandedState,
  type OnChangeFn,
  type PaginationState,
  type Row,
  type SortingState,
  type Table,
  type Updater,
  type VisibilityState
} from '@tanstack/react-table';
import { useQueryState } from 'nuqs';
import { getSortingStateParser } from '@/lib/parsers';
import type { ExtendedColumnSort } from '@/types/data-table';

export interface DataTableManualOptions {
  pagination: PaginationState;
  onPaginationChange: OnChangeFn<PaginationState>;
  /** Total page count the server reports — required by TanStack for manual pagination's `getCanNextPage()`/page-count display to work. */
  pageCount: number;
  /** Omit if the page has no sortable columns yet, or isn't ready to wire sorting through this hook. */
  sorting?: SortingState;
  onSortingChange?: OnChangeFn<SortingState>;
}

export function useDataTable<TData>({
  data,
  columns,
  globalFilter,
  columnIds,
  initialSorting,
  manual,
  sortParamKey = 'sort',
  getRowCanExpand
}: {
  data: TData[];
  columns: ColumnDef<TData>[];
  /** External (debounced) global-search value — client-side mode only, ignored (and optional) when `manual` is set. */
  globalFilter?: string;
  /** Column ids valid for the URL-persisted sort parser — rejects a tampered/stale `sort` param referencing a removed column. Only consulted in client-side mode. */
  columnIds: string[];
  initialSorting?: ExtendedColumnSort<TData>[];
  /** Present → manual/server-side mode: the caller drives pagination (required) and sorting (optional) themselves. Absent → client-side mode (default). */
  manual?: DataTableManualOptions;
  /**
   * URL param name for the (client-side-mode only) sort state — default `'sort'`. Override this
   * with a distinct value on EVERY `useDataTable` instance beyond the first when two or more of
   * this hook's tables render on the same page simultaneously (e.g. `environment-variables-table.tsx`
   * + `state-variables-table.tsx` both on `environment-variables-view.tsx`) — otherwise they silently
   * share one `sort` query param and collide (sorting one table falsely marks the other as sorted
   * too). The antd-side `usePlatformTableUrlState` solves the same problem with its `prefix`
   * option.
   */
  sortParamKey?: string;
  /**
   * Present → enables TanStack's row-expansion row model (a row can host an extra full-width
   * sub-row, e.g. `tool-call-history-view.tsx`'s arguments/result JSON panel — antd's `Table`
   * called this `expandable.expandedRowRender`). Pass a predicate deciding which rows may expand
   * (`() => true` if every row can); omit entirely for tables with no expand affordance. Pair with
   * `DataTable`'s `renderSubRow` prop to actually render the expanded content — this option alone
   * only wires the row model/state, it renders nothing by itself.
   */
  getRowCanExpand?: (row: Row<TData>) => boolean;
}): { table: Table<TData> } {
  const [urlSorting, setUrlSorting] = useQueryState(
    sortParamKey,
    getSortingStateParser<TData>(columnIds).withDefault(initialSorting ?? [])
  );
  const [columnFilters, setColumnFilters] = useState<ColumnFiltersState>([]);
  const [columnVisibility, setColumnVisibility] = useState<VisibilityState>({});
  const [expanded, setExpanded] = useState<ExpandedState>({});

  const sorting = manual ? (manual.sorting ?? []) : (urlSorting as SortingState);
  const onSortingChange: OnChangeFn<SortingState> = manual
    ? (manual.onSortingChange ?? (() => {}))
    : (updaterOrValue) => {
        const next =
          typeof updaterOrValue === 'function' ? updaterOrValue(urlSorting as SortingState) : updaterOrValue;
        void setUrlSorting(next as ExtendedColumnSort<TData>[]);
      };

  // oxlint-disable-next-line react/incompatible-library -- TanStack Table's own `useReactTable` returns a table instance with methods the React Compiler can't verify are memoization-safe; this is TanStack's documented API shape, not a bug in this call site.
  const table = useReactTable({
    data,
    columns,
    manualPagination: !!manual,
    manualSorting: !!manual && !!manual.sorting,
    pageCount: manual?.pageCount,
    state: {
      sorting,
      columnFilters,
      columnVisibility,
      expanded,
      ...(manual ? { pagination: manual.pagination } : { globalFilter: globalFilter ?? '' })
    },
    onSortingChange,
    onColumnFiltersChange: setColumnFilters,
    onColumnVisibilityChange: setColumnVisibility,
    onExpandedChange: setExpanded,
    getRowCanExpand,
    ...(manual ? { onPaginationChange: manual.onPaginationChange } : {}),
    getCoreRowModel: getCoreRowModel(),
    getSortedRowModel: getSortedRowModel(),
    getFilteredRowModel: getFilteredRowModel(),
    getPaginationRowModel: getPaginationRowModel(),
    getFacetedRowModel: getFacetedRowModel(),
    getFacetedUniqueValues: getFacetedUniqueValues(),
    getExpandedRowModel: getExpandedRowModel(),
    globalFilterFn: 'includesString',
    initialState: { pagination: { pageSize: 20 } }
  });

  return { table };
}

// Re-exported so a caller wiring manual mode doesn't need a second import for the updater-function
// shape TanStack's `onPaginationChange`/`onSortingChange` callbacks expect.
export type { Updater };
