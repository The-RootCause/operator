// Binds antd `Table`'s own page/sort/search state to nuqs query params instead of local
// `useState`, so refreshing the page or navigating back preserves them — the single most common
// gap found across this app's list tables (search/sort/page silently reset to defaults on
// reload). Built directly on antd `Table`'s native `onChange(pagination, filters, sorter)`
// signature (this codebase is antd Table, not TanStack Table — see `platform-table.tsx`'s own
// header comment) and `standardPagination`'s existing `{pageSize, showTotal}` shape, not a
// competing pagination convention.
//
// Sorting goes fully "controlled": once a page adopts this hook, its sortable columns must set
// `sortOrder: sortField === '<key>' ? sortOrder : undefined` themselves (antd's own controlled-sort
// pattern — matched by `column.key` or `dataIndex`, exactly like antd's own docs) and drop any
// `defaultSortOrder`, since a controlled `sortOrder` prop takes precedence over it and the two
// would otherwise silently disagree after the first render.

import { parseAsInteger, parseAsString, parseAsStringEnum, useQueryStates } from 'nuqs';
import { standardPagination } from './platform-table';
import type { SorterResult, TablePaginationConfig } from 'antd/es/table/interface';

type AntdSortOrder = 'ascend' | 'descend';

export function usePlatformTableUrlState(opts: {
  /** Fed into `standardPagination`'s `showTotal`, e.g. 'key' -> '12 keys'. */
  noun: string;
  /** Query-param prefix, only needed when a page renders more than one independent table/hook instance. */
  prefix?: string;
  defaultSort?: { field: string; order: AntdSortOrder };
}) {
  const p = opts.prefix ? `${opts.prefix}_` : '';

  // `sort`/`order` deliberately have NO `.withDefault()` — "absent from the URL" (null) and
  // "explicitly cancelled" must stay distinguishable, or a column matching `defaultSort` can never
  // actually be un-sorted: clicking it to cancel would write back exactly the default value, which
  // then gets silently omitted from the URL by nuqs's own default-omission behavior, making the
  // very next render re-derive "still sorted by the default" — an infinite stuck sort. `'none'` is
  // an explicit third state for "the user cancelled sorting," never applied until a real
  // interaction happens.
  const [state, setState] = useQueryStates({
    [`${p}q`]: parseAsString.withDefault(''),
    [`${p}page`]: parseAsInteger.withDefault(1),
    [`${p}sort`]: parseAsString,
    [`${p}order`]: parseAsStringEnum<AntdSortOrder | 'none'>(['ascend', 'descend', 'none'])
  });

  const search = state[`${p}q`] as string;
  const page = state[`${p}page`] as number;
  const sortParam = state[`${p}sort`] as string | null;
  const orderParam = state[`${p}order`] as AntdSortOrder | 'none' | null;

  let sortField: string | undefined;
  let sortOrder: AntdSortOrder | undefined;
  if (orderParam === 'none') {
    // Explicitly cancelled — never fall back to defaultSort.
    sortField = undefined;
    sortOrder = undefined;
  } else if (orderParam) {
    sortField = sortParam ?? opts.defaultSort?.field;
    sortOrder = orderParam;
  } else {
    // Never interacted with yet — use the page's declared initial sort, matching the old
    // per-column `defaultSortOrder` behavior these pages had before adopting this hook.
    sortField = opts.defaultSort?.field;
    sortOrder = opts.defaultSort?.order;
  }

  function setSearch(value: string) {
    // A new search narrows/widens the result set — always jump back to page 1, exactly like every
    // hand-rolled `setSearch` this hook replaces already did implicitly (page was never tracked at all).
    void setState({ [`${p}q`]: value || null, [`${p}page`]: 1 });
  }

  // Typed against antd's actual `onChange(pagination, filters, sorter, extra)` shape with the row
  // type erased to `any` — the body only reads pagination/sorter fields that don't depend on the
  // row shape, and typing this against a concrete `T` (or `object`) makes it structurally
  // incompatible with every specific `TableProps<Row>['onChange']` a caller assigns it to (function
  // parameter variance), which is exactly the error this shape avoids.
  function onTableChange(
    pagination: TablePaginationConfig,
    _filters: Record<string, unknown>,
    sorter: SorterResult<any> | SorterResult<any>[]
  ) {
    const s = Array.isArray(sorter) ? sorter[0] : sorter;
    const nextField = s?.order ? String(s.columnKey ?? s.field ?? '') : null;
    const nextOrder: AntdSortOrder | 'none' = s?.order ? (s.order as AntdSortOrder) : 'none';
    void setState({
      [`${p}page`]: pagination.current ?? 1,
      [`${p}sort`]: nextField,
      [`${p}order`]: nextOrder
    });
  }

  return {
    search,
    setSearch,
    page,
    pageSize: 20,
    sortField,
    sortOrder,
    onTableChange,
    pagination: { ...standardPagination(opts.noun), current: page }
  };
}
