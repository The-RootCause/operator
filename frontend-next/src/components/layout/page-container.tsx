import React from 'react';
import { Heading } from '../ui/heading';
import type { InfobarContent } from '@/components/ui/infobar';

function PageSkeleton() {
  return (
    <div
      role='status'
      aria-label='Loading page'
      className='flex flex-1 animate-pulse flex-col gap-4 p-4 md:px-6'
    >
      <div className='flex items-center justify-between'>
        <div>
          <div className='bg-muted mb-2 h-8 w-48 rounded' />
          <div className='bg-muted h-4 w-96 rounded' />
        </div>
      </div>
      <div className='bg-muted mt-6 h-40 w-full rounded-card' />
      <div className='bg-muted h-40 w-full rounded-card' />
    </div>
  );
}

export default function PageContainer({
  children,
  isLoading = false,
  access = true,
  accessFallback,
  pageTitle,
  pageDescription,
  infoContent,
  pageHeaderAction,
  pageTitleAddon,
  pageTitleLeading
}: {
  children: React.ReactNode;
  isLoading?: boolean;
  access?: boolean;
  accessFallback?: React.ReactNode;
  pageTitle?: React.ReactNode;
  pageDescription?: React.ReactNode;
  infoContent?: InfobarContent;
  pageHeaderAction?: React.ReactNode;
  /** Badge/chip rendered inline right of the title (design: "Main agent", "Production"). */
  pageTitleAddon?: React.ReactNode;
  /** Element left of the title block (e.g. the project's icon tile). */
  pageTitleLeading?: React.ReactNode;
}) {
  if (!access) {
    return (
      <div role='status' className='flex flex-1 items-center justify-center p-4 md:px-6'>
        {accessFallback ?? (
          <div className='text-muted-foreground text-center text-lg'>
            You do not have access to this page.
          </div>
        )}
      </div>
    );
  }

  const content = isLoading ? <PageSkeleton /> : children;

  const hasHeader = pageTitle || pageHeaderAction;

  return (
    // 2026-11 redesign: 32px page gutters, title block sits directly on the page surface (no
    // divider under it — the design separates header from content with whitespace only).
    <div className='flex flex-1 flex-col px-4 pt-6 pb-8 md:px-8 md:pt-7'>
      {hasHeader && (
        <div className='mb-6 flex flex-wrap items-end justify-between gap-x-4 gap-y-3'>
          <Heading
            title={pageTitle ?? ''}
            description={pageDescription}
            infoContent={infoContent}
            titleAddon={pageTitleAddon}
            leading={pageTitleLeading}
          />
          {pageHeaderAction && <div className='flex max-w-full shrink-0 flex-wrap items-center gap-2'>{pageHeaderAction}</div>}
        </div>
      )}
      {content}
    </div>
  );
}
