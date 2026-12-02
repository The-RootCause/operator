// Ported from the openstatusHQ/data-table-filters registry's `data-table-cell` block, adapted to
// this app's icon convention — see `data-table-cell-boolean.tsx`'s header comment for why (the
// upstream original imports `Star` from `lucide-react` directly; this uses `Icons.exclusive`, this
// app's existing star icon, via `@/components/icons`).

import { Icons } from '@/components/icons';

export function DataTableCellStar({ value }: { value: boolean }) {
  if (value) {
    return (
      <span className='ml-auto inline-flex items-center'>
        <Icons.exclusive className='size-4 fill-warning text-warning' aria-hidden='true' />
        <span className='sr-only'>Favorited</span>
      </span>
    );
  }
  return (
    <span className='ml-auto inline-flex items-center'>
      <Icons.exclusive className='size-4 text-muted-foreground/40' aria-hidden='true' />
      <span className='sr-only'>Not favorited</span>
    </span>
  );
}
