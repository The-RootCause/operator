'use client';

import { Dropdown, Input } from 'antd';
import { Icons } from '@/components/icons';
import { TYPE_FILTER_OPTIONS, type TypeFilter } from '../lib/matrix';
import { Toggle } from './variable-badges';

/** Search, type filter and the "Compare environments" toggle above the matrix. */
export function VariablesToolbar({
  search,
  onSearch,
  typeFilter,
  onTypeFilter,
  compare,
  onCompare,
  canCompare
}: {
  search: string;
  onSearch: (v: string) => void;
  typeFilter: TypeFilter;
  onTypeFilter: (v: TypeFilter) => void;
  compare: boolean;
  onCompare: (v: boolean) => void;
  canCompare: boolean;
}) {
  return (
    <div className='flex flex-wrap items-center gap-2 text-body'>
      <Input
        allowClear
        prefix={<Icons.search size={17} className='text-ink-5' />}
        placeholder='Search keys, descriptions or values'
        value={search}
        onChange={(e) => onSearch(e.target.value)}
        className='h-[34px] w-full rounded-input sm:w-[280px]'
      />
      <Dropdown
        trigger={['click']}
        menu={{
          selectable: true,
          selectedKeys: [typeFilter],
          onClick: ({ key }) => onTypeFilter(key as TypeFilter),
          items: TYPE_FILTER_OPTIONS.map((o) => ({ key: o.key, label: o.label }))
        }}
      >
        <button
          type='button'
          className='border-border bg-card text-ink-2 hover:bg-hover-wash inline-flex h-[34px] items-center gap-1.5 rounded-button border px-3 text-body'
        >
          <Icons.filter size={17} />
          {typeFilter === 'all' ? 'All types' : typeFilter}
        </button>
      </Dropdown>
      <div className='text-ink-2 ml-auto inline-flex items-center gap-2 text-body'>
        <Toggle id='vars-compare' checked={compare} onChange={onCompare} disabled={!canCompare} />
        <label htmlFor='vars-compare' id='vars-compare-label' className='cursor-pointer'>
          Compare environments
        </label>
      </div>
    </div>
  );
}
