'use client';

import { cn } from '@/lib/utils';
import type * as React from 'react';

/**
 * Dialog form anatomy (Add model / Add webhook endpoint): a 13px/500 label row with an
 * optional right-aligned control, the control itself, then a 12px muted hint and/or error. The
 * shared `field.TextField`/`field.SelectField` use the app-wide 14px label and description, so the
 * dialogs in this area compose their fields from these instead. Inputs pass `DIALOG_INPUT` to the
 * shared `Input`/`SelectTrigger` for the design's 40px / 14px control.
 */
export const DIALOG_INPUT = 'h-10 rounded-input px-3 text-sm md:text-sm';

export function DialogField({
  label,
  htmlFor,
  aside,
  hint,
  errors,
  children,
  className
}: {
  label: React.ReactNode;
  htmlFor?: string;
  aside?: React.ReactNode;
  hint?: React.ReactNode;
  errors?: unknown[];
  children: React.ReactNode;
  className?: string;
}) {
  const message = (errors ?? [])
    .map((e) => (typeof e === 'string' ? e : (e as { message?: string } | undefined)?.message))
    .filter(Boolean)
    .join(' ');
  return (
    <div className={cn('flex flex-col gap-1.5', className)}>
      <div className='flex items-center justify-between gap-3 text-body'>
        <label htmlFor={htmlFor} className='text-ink font-medium'>
          {label}
        </label>
        {aside}
      </div>
      {children}
      {hint && <div className='text-ink-4 text-xs'>{hint}</div>}
      {message && <div className='text-danger-text text-xs'>{message}</div>}
    </div>
  );
}

/** The design's small two-option switch beside a label ("Saved key | New key"). */
export function MiniSegmented<T extends string>({
  value,
  options,
  onChange
}: {
  value: T;
  options: { value: T; label: string }[];
  onChange: (value: T) => void;
}) {
  return (
    <div className='bg-sidebar flex gap-0.5 rounded-nav p-0.5 text-xs' role='radiogroup'>
      {options.map((o) => {
        const active = o.value === value;
        return (
          <button
            key={o.value}
            type='button'
            role='radio'
            aria-checked={active}
            onClick={() => onChange(o.value)}
            className={cn(
              'rounded-tag px-2 py-0.5 transition-colors',
              active ? 'bg-card text-ink font-medium shadow-xs' : 'text-ink-3 hover:text-ink'
            )}
          >
            {o.label}
          </button>
        );
      })}
    </div>
  );
}
