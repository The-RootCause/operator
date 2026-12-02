'use client';

// Collapsible "Initial state" JSON editor shown above the composer before a test conversation
// starts. Prefilled with the environment's declared state variables and their defaults; the text is
// validated client-side (`parseInitialState`) and the parsed object is sent as the start request's
// `state`. A backend 400 (`{field, message}`) is passed back in as `error` and shown inline.
// Below it, an optional replay clock pin (`clockOverride` + `clockFrozen`): the conversation clock
// every `{{system.*}}` variable reads — settable only here, at creation.

import { useId } from 'react';
import { Icons } from '@/components/icons';
import { Input } from '@/components/ui/input';
import { Switch } from '@/components/ui/switch';
import { Textarea } from '@/components/ui/textarea';
import type { ClockPinDraft } from '../lib/initial-state';
import { cn } from '@/lib/utils';

export function InitialStatePanel({
  open,
  onOpenChange,
  value,
  onChange,
  onReset,
  error,
  declaredCount,
  clockPin,
  onClockPinChange
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  value: string;
  onChange: (value: string) => void;
  onReset: () => void;
  error: string | null;
  declaredCount: number;
  clockPin: ClockPinDraft;
  onClockPinChange: (next: ClockPinDraft) => void;
}) {
  const pinned = clockPin.override.trim() !== '' || clockPin.frozen;
  const overrideId = useId();
  const frozenId = useId();
  return (
    <div className='border-border border-t px-4 pt-2.5'>
      <button
        type='button'
        onClick={() => onOpenChange(!open)}
        aria-expanded={open}
        className='text-ink-3 hover:text-ink flex items-center gap-1.5 text-meta font-medium transition-colors'
      >
        {open ? <Icons.chevronDown size={14} /> : <Icons.chevronRight size={14} />}
        <Icons.variables size={14} />
        Initial state
        <span className='text-ink-5 font-normal'>
          {declaredCount > 0 ? `· ${declaredCount} declared` : '· optional'}
          {pinned ? ' · clock pinned' : ''}
        </span>
        {error && !open && <Icons.alertCircle size={14} className='text-danger-text' />}
      </button>
      {open && (
        <div className='flex flex-col gap-1.5 pt-2'>
          <Textarea
            aria-label='Initial state JSON'
            aria-invalid={error ? true : undefined}
            spellCheck={false}
            value={value}
            onChange={(e) => onChange(e.target.value)}
            className='text-ink max-h-48 font-mono text-caption md:text-caption'
            placeholder='{ "customer_name": "Ada" }'
          />
          <div className='border-border flex flex-wrap items-center gap-x-4 gap-y-2 rounded-input border px-2.5 py-2'>
            <div className='text-ink-3 flex min-w-0 flex-1 items-center gap-2 text-caption'>
              <Icons.clock size={14} className='shrink-0' />
              <label htmlFor={overrideId} className='shrink-0'>
                Clock override
              </label>
              <Input
                id={overrideId}
                type='datetime-local'
                step={1}
                aria-label='Clock override (local time)'
                value={clockPin.override}
                onChange={(e) => onClockPinChange({ ...clockPin, override: e.target.value })}
                className='h-7 min-w-0 flex-1 font-mono text-caption md:text-caption'
              />
            </div>
            <div className='text-ink-3 flex shrink-0 items-center gap-2 text-caption'>
              <Switch
                id={frozenId}
                size='sm'
                checked={clockPin.frozen}
                onCheckedChange={(checked) => onClockPinChange({ ...clockPin, frozen: checked })}
                aria-label='Freeze the clock'
              />
              <label htmlFor={frozenId}>Frozen</label>
            </div>
            <span className='text-ink-5 basis-full text-caption'>
              Optional replay clock for {'{{system.*}}'} time values: starts at the override and advances with wall
              time, or stays put when frozen. Blank = real time. Only settable when the conversation starts.
            </span>
          </div>
          <div className='flex items-start justify-between gap-3'>
            <span className={cn('min-w-0 text-caption break-words', error ? 'text-danger-text' : 'text-ink-4')}>
              {error ??
                'Merged over declared defaults when the conversation starts. Available as {{state.key}} from the first turn.'}
            </span>
            <button
              type='button'
              onClick={onReset}
              className='text-ink-4 hover:text-ink inline-flex shrink-0 items-center gap-1 text-caption transition-colors'
            >
              <Icons.refresh size={12} /> Reset
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
