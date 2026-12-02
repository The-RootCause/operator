'use client';

import * as React from 'react';
import { cn } from '@/lib/utils';
import { variableType, type EnvVar } from '../lib/variable-schema';

/** Small pieces shared by the variables matrix, its detail panel and the create/edit modal. */

export function Tag({
  tone,
  children
}: {
  tone: 'primary' | 'brand' | 'warning' | 'neutral';
  children: React.ReactNode;
}) {
  return (
    <span
      className={cn(
        'shrink-0 rounded-tag px-1.5 font-sans text-caption font-normal whitespace-nowrap',
        tone === 'primary'
          ? 'bg-primary-soft text-primary-text'
          : tone === 'warning'
            ? 'bg-warning-soft text-warning-text'
            : tone === 'neutral'
              ? 'bg-surface-sunken text-ink-3'
              : 'bg-brand-soft text-brand-text'
      )}
    >
      {children}
    </span>
  );
}

/** The declared `variables.yaml` type as a small badge (`string` when absent). */
export function TypeBadge({ variable }: { variable: Pick<EnvVar, 'type'> | undefined }) {
  return (
    <span className='bg-surface-sunken text-ink-3 shrink-0 rounded-tag px-1.5 font-mono text-caption'>
      {variableType(variable)}
    </span>
  );
}

export function SameValue({ envName }: { envName?: string }) {
  return (
    <span className='text-ink-5 inline-flex items-center gap-1 text-body'>
      <span className='inline-flex w-[15px] justify-center font-mono text-sm leading-none'>=</span>
      {envName ? `Same as ${envName}` : 'Same'}
    </span>
  );
}

/** The design's 34×20 pill toggle (antd's Switch has no matching size). */
export function Toggle({
  id,
  checked,
  disabled,
  onChange
}: {
  id: string;
  checked: boolean;
  disabled?: boolean;
  onChange: (v: boolean) => void;
}) {
  return (
    <button
      id={id}
      type='button'
      role='switch'
      // Named by its visible label (`${id}-label`); an aria-label here overrode it with "Toggle".
      aria-labelledby={`${id}-label`}
      aria-checked={checked}
      disabled={disabled}
      onClick={() => onChange(!checked)}
      className={cn(
        'relative h-5 w-[34px] shrink-0 rounded-full transition-colors disabled:opacity-50',
        checked ? 'bg-primary' : 'bg-border-strong'
      )}
    >
      <span
        className={cn(
          'bg-card absolute top-0.5 size-4 rounded-full shadow-xs transition-all',
          checked ? 'right-0.5' : 'left-0.5'
        )}
      />
    </button>
  );
}

/** Trims an instruction line to the design's "…point the user to vars.X." window around the match. */
export function Snippet({ text, refKey }: { text: string; refKey: string }) {
  const braced = `{{vars.${refKey}}}`;
  const token = text.includes(braced) ? braced : `vars.${refKey}`;
  const at = text.indexOf(token);
  if (at < 0) return <>{text}</>;
  const start = Math.max(0, at - 18);
  const before = (start > 0 ? '…' : '') + text.slice(start, at).trimStart();
  return (
    <>
      {before}
      <span className='text-brand-text'>{token}</span>
      {text.slice(at + token.length)}
    </>
  );
}

/** Where the declarations live: the schema is versioned in git, values stay per environment. */
export function DeclarationHint({ className }: { className?: string }) {
  return (
    <p className={cn('text-ink-4 text-xs leading-5', className)}>
      The variable schema (key, type, secret flag, description) is versioned in{' '}
      <span className='font-mono'>variables.yaml</span> and state declarations in{' '}
      <span className='font-mono'>state/variables.yaml</span>; values stay per environment.
    </p>
  );
}
