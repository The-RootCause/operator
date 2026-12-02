import type * as React from 'react';

/** The project overview's bottom card: 14px/600 title row (14px 20px, hairline divider), flush body. */
export function OverviewCard({ title, action, children }: { title: string; action?: React.ReactNode; children: React.ReactNode }) {
  return (
    <section className='bg-card border-border flex min-w-0 flex-col rounded-card border'>
      <header className='border-border flex items-center justify-between border-b px-5 py-3.5'>
        <h3 className='text-ink text-sm font-semibold'>{title}</h3>
        {action}
      </header>
      {children}
    </section>
  );
}
