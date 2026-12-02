import { InfoButton } from '@/components/ui/info-button';
import type { InfobarContent } from '@/components/ui/infobar';
import type * as React from 'react';

interface HeadingProps {
  title: React.ReactNode;
  description?: React.ReactNode;
  infoContent?: InfobarContent;
  /** Rendered inline right of the title — e.g. a "Main agent" / "Production" badge. */
  titleAddon?: React.ReactNode;
  /** Rendered left of the title block — e.g. the project's icon tile. */
  leading?: React.ReactNode;
}

/**
 * Page title block, 2026-11 redesign: 34px/600/-0.02em ink title with a 13px muted description
 * line beneath (every screen of the design canvas uses this exact pairing).
 */
export function Heading({ title, description, infoContent, titleAddon, leading }: HeadingProps) {
  return (
    <div className='flex min-w-0 items-center gap-4'>
      {leading}
      <div className='min-w-0'>
        <div className='flex items-center gap-2.5'>
          <h2 className='text-ink truncate text-display leading-tight font-semibold tracking-tight'>
            {title}
          </h2>
          {titleAddon}
          {infoContent && (
            <div className='pt-1'>
              <InfoButton content={infoContent} />
            </div>
          )}
        </div>
        {description ? <div className='text-ink-4 mt-1 text-body leading-5'>{description}</div> : null}
      </div>
    </div>
  );
}
