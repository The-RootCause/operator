// Shared client-side filter predicate for list pages whose "filtering" is really just narrowing an
// already-fetched array (as opposed to `conversations`/`tool-call-history`, which filter server-side
// via query params). Exists so a page's `FilterBar` provably narrows `dataSource` instead of every
// page hand-rolling its own `.filter(...)` — or, worst case, rendering a `FilterBar` that updates
// state but never actually filters anything.

import { useMemo } from 'react';

export function useFilteredRows<T>(
  rows: T[] | undefined,
  search: string,
  searchKeys: (keyof T)[],
  chips?: { active: boolean; predicate: (row: T) => boolean }[]
): { rows: T[]; hasActiveFilters: boolean } {
  const activeChips = (chips ?? []).filter((c) => c.active);
  const hasActiveFilters = search.trim().length > 0 || activeChips.length > 0;

  const filtered = useMemo(() => {
    if (!rows) return [];
    const q = search.trim().toLowerCase();
    return rows.filter((row) => {
      if (q) {
        const haystack = searchKeys
          .map((key) => row[key])
          .filter((value) => value !== null && value !== undefined)
          .join(' ')
          .toLowerCase();
        if (!haystack.includes(q)) return false;
      }
      return activeChips.every((chip) => chip.predicate(row));
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- `searchKeys`/`chips` are expected to be fresh arrays per render (inline literals at call sites); depending on `rows`/`search`/each chip's active flag is what actually matters here.
  }, [rows, search, (chips ?? []).map((c) => c.active).join(','), searchKeys.join(',')]);

  return { rows: filtered, hasActiveFilters };
}
