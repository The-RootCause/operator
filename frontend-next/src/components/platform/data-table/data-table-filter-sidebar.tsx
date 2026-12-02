'use client';

// Persistent left-column filter sidebar — the visual/UX pattern borrowed from the OpenStatus
// `data-table-filters` reference project's `DataTableFilterControls` (see the openstatusHQ/
// data-table-filters repo, https://data-table.openstatus.dev): collapsible accordion sections per
// filterable field, checkboxes-with-live-counts for enum-like fields, a dual-handle range slider for
// numeric fields. Their own component is built against a store/context system this kit deliberately
// doesn't adopt — this is a hand-built equivalent within our own
// `components/platform/data-table/**` kit's architecture: a plain, prop-driven component (same shape
// as `DataTableToolbar`'s `facetedFilters` prop), not a context consumer. The caller (the page) owns
// all filter state — server-side params via `useQueryStates`, client-side TanStack `columnFilters`
// for anything with no server-side equivalent — and just hands this component pre-computed section
// data, mirroring how `data-table-faceted-filter.tsx`'s count computation already works (that
// component's `column.getFacetedUniqueValues()` approach informed the checkbox-count props shape
// here, adapted since the tool-call history's enum filters — agent/tool/status — are server params, not
// TanStack column filters, so their counts are computed by the caller directly off the currently
// loaded rows rather than via `getFacetedUniqueValues()`).

import * as React from 'react';
import {
  Accordion,
  AccordionContent,
  AccordionItem,
  AccordionTrigger
} from '@/components/ui/accordion';
import { Checkbox } from '@/components/ui/checkbox';
import { Slider } from '@/components/ui/slider';
import { cn } from '@/lib/utils';

export interface FacetCheckboxOption {
  value: string;
  label: string;
  /** Live count of currently-loaded rows matching this option — same idea as `data-table-faceted-filter.tsx`'s per-option count, just sourced by the caller instead of `column.getFacetedUniqueValues()`. */
  count: number;
}

export type FilterSidebarSection =
  | {
      type: 'checkbox';
      id: string;
      title: string;
      options: FacetCheckboxOption[];
      selected: string[];
      onToggle: (value: string) => void;
    }
  | {
      type: 'slider';
      id: string;
      title: string;
      min: number;
      max: number;
      value: [number, number];
      onValueChange: (value: [number, number]) => void;
      formatValue?: (value: number) => string;
    }
  | {
      type: 'custom';
      id: string;
      title: string;
      content: React.ReactNode;
    };

export function DataTableFilterSidebar({
  sections,
  className
}: {
  sections: FilterSidebarSection[];
  className?: string;
}) {
  return (
    // `bg-muted` at FULL opacity, not `bg-card` — `--card` and `--background` sit
    // within 1% OKLCH lightness of each other in this theme (see `data-table.tsx`'s matching
    // comment), so `bg-card` rendered this panel as functionally invisible against the page. A
    // diluted `bg-muted/30` measures only a ~1/255 RGB difference when pixel-sampled — full opacity
    // is the smallest step that actually reads as a visible surface, consistent with the table's own
    // `bg-card`+full-opacity-`bg-muted`-header treatment, so filters and tables look the same.
    <div className={cn('w-full shrink-0 rounded-md border bg-muted px-3', className)}>
      <Accordion multiple defaultValue={sections.map((s) => s.id)}>
        {sections.map((section) => (
          <AccordionItem key={section.id} value={section.id}>
            <AccordionTrigger className='text-sm font-semibold'>{section.title}</AccordionTrigger>
            <AccordionContent>
              {section.type === 'checkbox' && (
                <div className='flex flex-col gap-0.5'>
                  {section.options.length === 0 && (
                    <p className='px-1 py-1 text-xs text-muted-foreground'>No values yet.</p>
                  )}
                  {section.options.map((option) => {
                    const checked = section.selected.includes(option.value);
                    return (
                      <label
                        key={option.value}
                        className='flex cursor-pointer items-center gap-2 rounded-sm px-1 py-1 text-sm hover:bg-accent'
                      >
                        <Checkbox
                          checked={checked}
                          onCheckedChange={() => section.onToggle(option.value)}
                        />
                        <span className='flex-1 truncate'>{option.label}</span>
                        <span className='font-mono text-xs text-muted-foreground'>
                          {option.count}
                        </span>
                      </label>
                    );
                  })}
                </div>
              )}
              {section.type === 'slider' && (
                <div className='flex flex-col gap-3 px-1 py-2'>
                  <div className='flex items-center justify-between text-xs font-mono text-muted-foreground'>
                    <span>{(section.formatValue ?? String)(section.value[0])}</span>
                    <span>{(section.formatValue ?? String)(section.value[1])}</span>
                  </div>
                  <Slider
                    min={section.min}
                    max={section.max}
                    value={section.value}
                    onValueChange={(value) => section.onValueChange(value as [number, number])}
                    disabled={section.min === section.max}
                  />
                </div>
              )}
              {section.type === 'custom' && section.content}
            </AccordionContent>
          </AccordionItem>
        ))}
      </Accordion>
    </div>
  );
}
