'use client';

// The main shell: shadcn `<Table>` driven by a TanStack `Table<TData>` instance (via `flexRender`),
// plus a pagination footer. Loading renders `DataTableSkeleton` (already vendored, unused until
// now); empty renders a centered icon+headline+subtext matching the visual weight of this app's
// existing antd `Empty` usage elsewhere, just in shadcn styling.
//
// Container background + header shading: the outer wrapper's plain `border` with no
// fill, plus shadcn's own `TableHeader` (`components/ui/table.tsx`) having no background at all,
// read as "no visible table" against this theme's `--background`/`--card` — both are within 1%
// OKLCH lightness of each other (`oklch(0.99 0 0)` vs `oklch(1 0 0)`), so a borderless/unfilled
// table body was nearly indistinguishable from the page it sits on. Fixed by giving the container an
// explicit `bg-card` fill and shading the header row with `bg-muted` at FULL opacity, not `/50` —
// pixel sampling shows that `bg-muted/50` only produced a ~6/255 RGB difference against
// `bg-card` (imperceptible), while full-opacity `bg-muted` is the smallest step that actually reads
// as a distinct band above the data rows on a real screenshot, not just in the DOM. `DataTableFilterSidebar`
// got the identical full-opacity `bg-muted` treatment for the same reason (see its own comment).
// Row `hover:bg-transparent` on the header row only (data rows keep `TableRow`'s own
// `hover:bg-muted/50` from the shared primitive) since a hovering header row otherwise looks like a
// broken hover state on non-interactive header cells.

import { flexRender, type Row, type Table as TanstackTable } from '@tanstack/react-table';
import * as React from 'react';
import type { ReactNode } from 'react';
import { Icons } from '@/components/icons';
import { Button } from '@/components/ui/button';
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue
} from '@/components/ui/select';
import {
  Table as ShadcnTable,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow
} from '@/components/ui/table';
import { DataTableSkeleton } from '@/components/ui/table/data-table-skeleton';

export function DataTable<TData>({
  table,
  toolbar,
  loading,
  emptyState,
  filteredEmptyState,
  hasActiveFilters,
  onRowClick,
  renderSubRow
}: {
  table: TanstackTable<TData>;
  toolbar?: ReactNode;
  loading?: boolean;
  emptyState: { title: string; description?: string };
  filteredEmptyState?: { title: string; description?: string };
  hasActiveFilters?: boolean;
  /** Optional — makes every row clickable (cursor-pointer + onClick), matching antd `PlatformTable`'s `onRow` convention this kit is replacing. Row-internal action buttons/switches must still call `e.stopPropagation()` themselves, same as before. */
  onRowClick?: (row: TData) => void;
  /**
   * Optional — renders an extra full-width row directly below any row where `row.getIsExpanded()`
   * is true (requires `useDataTable`'s `getRowCanExpand` option and a column with a
   * `row.toggleExpanded()` trigger, e.g. a chevron button — this component doesn't add one itself).
   * Matches antd `Table`'s `expandable.expandedRowRender` this kit is replacing, e.g.
   * `tool-call-history-view.tsx`'s side-by-side arguments/result JSON panel.
   */
  renderSubRow?: (row: Row<TData>) => ReactNode;
}) {
  const columnCount = table.getAllColumns().length;

  if (loading) {
    return (
      <div className='flex flex-1 flex-col gap-4'>
        {toolbar}
        <DataTableSkeleton columnCount={columnCount} withViewOptions={false} />
      </div>
    );
  }

  const rows = table.getRowModel().rows;
  const shownEmptyState = hasActiveFilters && filteredEmptyState ? filteredEmptyState : emptyState;

  return (
    <div className='flex flex-1 flex-col gap-4'>
      {toolbar}
      <div className='overflow-hidden rounded-md border bg-card'>
        <ShadcnTable>
          <TableHeader className='bg-muted'>
            {table.getHeaderGroups().map((headerGroup) => (
              <TableRow key={headerGroup.id} className='hover:bg-transparent'>
                {headerGroup.headers.map((header) => (
                  <TableHead key={header.id} colSpan={header.colSpan}>
                    {header.isPlaceholder
                      ? null
                      : flexRender(header.column.columnDef.header, header.getContext())}
                  </TableHead>
                ))}
              </TableRow>
            ))}
          </TableHeader>
          <TableBody>
            {rows.length ? (
              rows.map((row) => (
                <React.Fragment key={row.id}>
                  <TableRow
                    data-state={row.getIsSelected() && 'selected'}
                    onClick={onRowClick ? () => onRowClick(row.original) : undefined}
                    className={onRowClick ? 'cursor-pointer' : undefined}
                  >
                    {row.getVisibleCells().map((cell) => (
                      <TableCell key={cell.id}>
                        {flexRender(cell.column.columnDef.cell, cell.getContext())}
                      </TableCell>
                    ))}
                  </TableRow>
                  {renderSubRow && row.getIsExpanded() && (
                    <TableRow className='hover:bg-transparent'>
                      <TableCell colSpan={columnCount} className='bg-muted/30 p-4'>
                        {renderSubRow(row)}
                      </TableCell>
                    </TableRow>
                  )}
                </React.Fragment>
              ))
            ) : (
              <TableRow className='hover:bg-transparent'>
                <TableCell colSpan={columnCount} className='h-48 text-center'>
                  <div className='flex flex-col items-center justify-center gap-1.5 py-6'>
                    <div className='flex size-10 items-center justify-center rounded-full bg-muted'>
                      <Icons.search className='size-5 text-muted-foreground' />
                    </div>
                    <p className='text-sm font-medium'>{shownEmptyState.title}</p>
                    {shownEmptyState.description && (
                      <p className='text-sm text-muted-foreground'>{shownEmptyState.description}</p>
                    )}
                  </div>
                </TableCell>
              </TableRow>
            )}
          </TableBody>
        </ShadcnTable>
      </div>
      {rows.length > 0 && <DataTablePagination table={table} />}
    </div>
  );
}

function DataTablePagination<TData>({ table }: { table: TanstackTable<TData> }) {
  return (
    <div className='flex items-center justify-between gap-4 overflow-auto'>
      <div className='flex-1 text-sm whitespace-nowrap text-muted-foreground'>
        {table.getFilteredRowModel().rows.length} row(s) total
      </div>
      <div className='flex items-center gap-4 sm:gap-6 lg:gap-8'>
        <div className='flex items-center gap-2'>
          <p className='text-sm font-medium whitespace-nowrap'>Rows per page</p>
          <Select
            value={`${table.getState().pagination.pageSize}`}
            onValueChange={(value) => table.setPageSize(Number(value))}
          >
            <SelectTrigger className='h-8 w-[4.5rem]'>
              <SelectValue placeholder={table.getState().pagination.pageSize} />
            </SelectTrigger>
            <SelectContent side='top'>
              {[10, 20, 30, 50].map((pageSize) => (
                <SelectItem key={pageSize} value={`${pageSize}`}>
                  {pageSize}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
        <div className='flex items-center justify-center text-sm font-medium'>
          Page {table.getState().pagination.pageIndex + 1} of {Math.max(1, table.getPageCount())}
        </div>
        <div className='flex items-center gap-2'>
          <Button
            variant='outline'
            size='icon'
            className='hidden size-8 lg:flex'
            onClick={() => table.setPageIndex(0)}
            disabled={!table.getCanPreviousPage()}
          >
            <Icons.chevronsLeft className='size-4' />
          </Button>
          <Button
            variant='outline'
            size='icon'
            className='size-8'
            onClick={() => table.previousPage()}
            disabled={!table.getCanPreviousPage()}
          >
            <Icons.chevronLeft className='size-4' />
          </Button>
          <Button
            variant='outline'
            size='icon'
            className='size-8'
            onClick={() => table.nextPage()}
            disabled={!table.getCanNextPage()}
          >
            <Icons.chevronRight className='size-4' />
          </Button>
          <Button
            variant='outline'
            size='icon'
            className='hidden size-8 lg:flex'
            onClick={() => table.setPageIndex(table.getPageCount() - 1)}
            disabled={!table.getCanNextPage()}
          >
            <Icons.chevronsRight className='size-4' />
          </Button>
        </div>
      </div>
    </div>
  );
}
