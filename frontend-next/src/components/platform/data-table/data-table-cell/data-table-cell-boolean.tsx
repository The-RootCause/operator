// Ported from the openstatusHQ/data-table-filters registry's `data-table-cell` block
// (`npx shadcn add https://data-table.openstatus.dev/r/data-table-cell.json`), adapted to this
// app's own icon convention: the original uses `lucide-react`'s `Check`/`Minus` directly, but this
// app's CLAUDE.md requires every icon go through `@/components/icons` (the app's Lucide
// wrapper) — never a raw icon-library import. Behavior/props are otherwise unchanged from upstream.

import { Icons } from '@/components/icons';

export function DataTableCellBoolean({ value, color }: { value: boolean; color?: string }) {
  if (value) {
    return (
      <Icons.check
        className={`ml-auto size-4 ${color ? '' : 'text-foreground'}`}
        style={color ? { color } : undefined}
      />
    );
  }
  return (
    <Icons.minus
      className={`ml-auto size-4 ${color ? '' : 'text-muted-foreground/50'}`}
      style={color ? { color } : undefined}
    />
  );
}
