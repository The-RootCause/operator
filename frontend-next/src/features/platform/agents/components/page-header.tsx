import type * as React from 'react';

/** The design's list-page header (14 / 21): 34px / 600 / -0.02em title at line-height 1, 8px gap,
 * 13px muted description, actions bottom-aligned on the right. */
export function ListPageHeader({
  title,
  description,
  actions
}: {
  title: React.ReactNode;
  description?: React.ReactNode;
  actions?: React.ReactNode;
}) {
  return (
    <div className='flex flex-wrap items-end justify-between gap-x-4 gap-y-3'>
      <div className='flex min-w-0 flex-col gap-2'>
        <h2 className='text-ink text-display leading-none font-semibold tracking-tight'>{title}</h2>
        {description && <div className='text-ink-3 text-body'>{description}</div>}
      </div>
      {actions && <div className='flex shrink-0 items-center gap-2'>{actions}</div>}
    </div>
  );
}

/** 34px primary action button-link ("New agent", "New tool"). */
export const PRIMARY_LINK_BUTTON =
  'bg-primary text-primary-foreground hover:bg-primary-hover hover:text-primary-foreground inline-flex h-[34px] shrink-0 items-center gap-1.5 rounded-button px-3.5 text-body font-medium whitespace-nowrap transition-colors';
