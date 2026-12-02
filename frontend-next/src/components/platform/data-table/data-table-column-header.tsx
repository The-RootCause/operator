'use client';

// Canonical shadcn/tablecn `DataTableColumnHeader` shape: label + a chevron trigger opening a
// small dropdown (asc / desc / hide). Clicking the label itself cycles asc -> desc -> none,
// matching TanStack Table's default `column.toggleSorting()` behavior.

import type { Column } from '@tanstack/react-table';
import { Icons } from '@/components/icons';
import { Button } from '@/components/ui/button';
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger
} from '@/components/ui/dropdown-menu';
import { cn } from '@/lib/utils';

export function DataTableColumnHeader<TData, TValue>({
  column,
  title,
  className
}: {
  column: Column<TData, TValue>;
  title: string;
  className?: string;
}) {
  if (!column.getCanSort()) {
    return <div className={cn('text-sm font-medium', className)}>{title}</div>;
  }

  const sorted = column.getIsSorted();

  return (
    <div className={cn('flex items-center gap-1', className)}>
      <Button
        variant='ghost'
        size='sm'
        className='-ml-2 h-8 gap-1.5 px-2 data-[state=open]:bg-accent'
        onClick={() => column.toggleSorting(sorted === 'asc')}
      >
        <span>{title}</span>
        {sorted === 'desc' ? (
          <Icons.chevronDown className='size-3.5' />
        ) : sorted === 'asc' ? (
          <Icons.chevronUp className='size-3.5' />
        ) : (
          <Icons.chevronsUpDown className='size-3.5 text-muted-foreground/60' />
        )}
      </Button>
      <DropdownMenu>
        <DropdownMenuTrigger render={<Button variant='ghost' size='icon' className='size-6' />}>
          <Icons.chevronDown className='size-3' />
        </DropdownMenuTrigger>
        <DropdownMenuContent align='start'>
          <DropdownMenuItem onClick={() => column.toggleSorting(false)}>
            <Icons.chevronUp className='mr-2 size-3.5 text-muted-foreground/70' />
            Asc
          </DropdownMenuItem>
          <DropdownMenuItem onClick={() => column.toggleSorting(true)}>
            <Icons.chevronDown className='mr-2 size-3.5 text-muted-foreground/70' />
            Desc
          </DropdownMenuItem>
          {column.getCanHide() && (
            <>
              <DropdownMenuSeparator />
              <DropdownMenuItem onClick={() => column.toggleVisibility(false)}>
                <Icons.eyeOff className='mr-2 size-3.5 text-muted-foreground/70' />
                Hide
              </DropdownMenuItem>
            </>
          )}
        </DropdownMenuContent>
      </DropdownMenu>
    </div>
  );
}
