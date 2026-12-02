// Ported from the openstatusHQ/data-table-filters registry's `data-table-cell` block
// (`npx shadcn add https://data-table.openstatus.dev/r/data-table-cell.json`, run from
// `frontend-next/`) — self-contained, store/context-independent cell renderers, confirmed usable
// standalone (direct prop-driven, no `DataTableStoreProvider` dependency) against the shared
// TanStack Table + shadcn `components/platform/data-table/**` kit.
//
// NOT a 1:1 copy of every installed file — the raw `shadcn add` pulled in the OpenStatus project's
// entire schema-driven layer (store/adapter/schema/nuqs-parser/infinite-scroll-root/filter-sidebar
// system, ~70 files under a fresh `src/components/data-table/` + `src/lib/store/` etc.), which
// directly competes with the `useDataTable`/`DataTable` kit the app's tables are built on. That
// whole layer, plus its `lucide-react`/`@radix-ui/*`/`@tanstack/react-table@9`/
// `@tanstack/react-virtual`/`@date-fns/utc` dependency bump (the installer silently upgraded
// `@tanstack/react-table` from this repo's pinned `^8.21.3` to `^9.2.3` — a breaking major version
// the whole existing kit is built against), was deleted; only the 12 `DataTableCell*` renderer
// files survived, moved from the installer's `src/components/data-table/data-table-cell/` into this
// kit's own directory.
//
// Three of the twelve needed real adaptation, not just a file move:
// - `DataTableCellBoolean`/`DataTableCellStar` imported `lucide-react` icons directly — this app's
//   CLAUDE.md requires every icon go through `@/components/icons` (the app's Lucide wrapper —
//   size/stroke tokens, aria rules), never a raw icon-library import. Re-pointed at
//   `Icons.check`/`Icons.minus`/`Icons.exclusive`.
// - `DataTableCellTimestamp` wrapped a `HoverCardTimestamp` (UTC/local/relative rows, a
//   copy-to-clipboard button) pulling in `@date-fns/utc` + a bespoke `useCopyToClipboard` hook —
//   more machinery than one monospace timestamp column needs. Rewritten to wrap this
//   app's own `formatExactTime`/`formatRelativeTime` (`@/lib/utils`), shown via a shadcn
//   `Tooltip` + `font-mono`.
// - `DataTableCellText` was dropped entirely — redundant with this kit's own
//   `data-table-truncated-cell.tsx`/`TruncatedCell`, already doing the same truncate+tooltip job.
//
// The other eight (`Code`, `Number`, `Badge`, `Bar`, `Heatmap`, `Gauge`, `LevelIndicator`,
// `StatusCode`) are byte-for-byte the installed source — each is a plain, prop-driven function
// component with no store/context dependency. `StatusCode`'s `getStatusColor` (`@/lib/request/
// status-code.ts`) and `Badge`/`Bar`/`Heatmap`/`Gauge`'s `hexToRgb`/`boxRadiusClassName`
// (`@/lib/colors.ts`/`@/lib/style.ts`) came along as their only real dependencies — small,
// zero-new-npm-package utility files, kept as-is.

export { DataTableCellCode } from './data-table-cell-code';
export { DataTableCellNumber } from './data-table-cell-number';
export { DataTableCellBar } from './data-table-cell-bar';
export { DataTableCellHeatmap } from './data-table-cell-heatmap';
export { DataTableCellGauge } from './data-table-cell-gauge';
export { DataTableCellTimestamp } from './data-table-cell-timestamp';
export { DataTableCellBadge } from './data-table-cell-badge';
export { DataTableCellBoolean } from './data-table-cell-boolean';
export { DataTableCellStar } from './data-table-cell-star';
export { DataTableCellStatusCode } from './data-table-cell-status-code';
export { DataTableCellLevelIndicator } from './data-table-cell-level-indicator';
