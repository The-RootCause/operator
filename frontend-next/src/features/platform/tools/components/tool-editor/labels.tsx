import * as React from 'react';

/** Icon + label for a SubNav tab (tool editor tab strip). */
export function TabLabel({ icon, children }: { icon: React.ReactNode; children: React.ReactNode }) {
  return (
    <span className='inline-flex items-center gap-1.5'>
      {icon}
      {children}
    </span>
  );
}

/** A small muted label above a control — used throughout the Source sub-block so two adjacent
 * inputs (a state key and its fallback, e.g.) are never left to speak for themselves. */
export function FieldLabel({ children }: { children: React.ReactNode }) {
  return <span className='text-ink-4 text-caption leading-none'>{children}</span>;
}

/** Small label above a control inside a card (Endpoint/Headers rows). */
export function RowLabel({ children }: { children: React.ReactNode }) {
  return <div className='text-ink-4 mb-1.5 text-xs'>{children}</div>;
}
