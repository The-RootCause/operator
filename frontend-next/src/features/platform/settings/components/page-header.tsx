import { cn } from '@/lib/utils';
import type * as React from 'react';

/**
 * The design's page title block, exactly as the markup sets it: 34px (or 30px in settings) / 600 /
 * -0.02em with `line-height:1`, an 8px gap to the 13px description, actions bottom-aligned on the
 * right, and the page's own gap below (20px on 10/12, passed via `className`). Used instead of
 * `PageContainer`'s `pageTitle` (whose shared `Heading` uses a looser line-height and a 4px gap)
 * on this group's pages.
 */
export function PageHeader({
  title,
  description,
  action,
  size = 'display',
  className
}: {
  title: React.ReactNode;
  description?: React.ReactNode;
  action?: React.ReactNode;
  size?: 'display' | 'settings';
  className?: string;
}) {
  return (
    <div className={cn('flex flex-wrap items-end justify-between gap-x-4 gap-y-3', className)}>
      <div className='flex min-w-0 flex-col gap-2'>
        <h2
          className={cn(
            'text-ink truncate font-semibold tracking-tight',
            size === 'display' ? 'text-display' : 'text-3xl',
            // After the size: tailwind-merge drops a `leading-*` that precedes a `text-<size>`.
            'leading-none'
          )}
        >
          {title}
        </h2>
        {description && <div className='text-ink-3 text-body'>{description}</div>}
      </div>
      {action && <div className='flex shrink-0 items-center gap-2'>{action}</div>}
    </div>
  );
}
