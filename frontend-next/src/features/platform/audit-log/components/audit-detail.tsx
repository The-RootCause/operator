'use client';

import * as React from 'react';
import { Icons } from '@/components/icons';
import { Eyebrow } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import type { AuditLogEntry } from '@/types/platform';
import {
  actorName,
  asRecord,
  canonicalEvent,
  describe,
  type EnvInfo,
  fmt,
  initials,
  type Me,
  whenLabel
} from './audit-log-lib';

export function AuditDetail({
  entry,
  me,
  env,
  onClose
}: {
  entry: AuditLogEntry;
  me: Me;
  env: EnvInfo | null;
  onClose: () => void;
}) {
  const [view, setView] = React.useState<'diff' | 'json'>('diff');
  const before = asRecord(entry.before);
  const after = asRecord(entry.after);
  const keys = [...new Set([...Object.keys(before ?? {}), ...Object.keys(after ?? {})])];
  const changed = keys.filter((k) => JSON.stringify(before?.[k]) !== JSON.stringify(after?.[k]));
  const unchanged = keys.filter((k) => !changed.includes(k));
  const d = describe(entry);
  const actor = actorName(entry, me);
  const event = canonicalEvent(entry);

  return (
    // The column stretches to the list's height; the panel itself sticks to the top of the scroll
    // container (`#platform-main-content`, below the topbar) so it stays in view for a row picked
    // further down the list, and scrolls internally when its own content is taller than the viewport.
    // < lg: a slide-over on the right edge instead of a docked column.
    <aside className='bg-card border-border shrink-0 lg:w-[400px] lg:border-l max-lg:fixed max-lg:inset-y-0 max-lg:right-0 max-lg:z-40 max-lg:w-full max-lg:max-w-[400px] max-lg:overflow-y-auto max-lg:border-l max-lg:shadow-modal'>
      <div className='flex flex-col lg:sticky lg:top-0 lg:max-h-[calc(100dvh-var(--topbar-height))] lg:overflow-y-auto'>
        <div className='border-surface-sunken flex flex-col gap-2 border-b px-[22px] py-5'>
          <div className='flex items-center gap-2'>
            <div className='text-ink min-w-0 flex-1 truncate text-base font-semibold first-letter:uppercase'>
              {d.verb} {d.noun} {d.label ?? ''}
            </div>
            <button
              type='button'
              onClick={onClose}
              aria-label='Close'
              className='text-ink-4 hover:text-ink flex'
            >
              <Icons.close size={19} />
            </button>
          </div>
          <div className='grid grid-cols-[90px_1fr] gap-y-1.5 text-meta'>
            <div className='text-ink-4'>By</div>
            <div className='text-ink flex min-w-0 items-center gap-1.5'>
              <span className='bg-avatar text-avatar-foreground inline-flex size-[18px] shrink-0 items-center justify-center rounded-full text-2xs leading-none font-bold'>
                {initials(actor)}
              </span>
              <span className='truncate'>
                {actor}
                {entry.actorEmail && entry.actorEmail !== actor
                  ? ` · ${entry.actorEmail}`
                  : ` · ${entry.actorType.toLowerCase()}`}
              </span>
            </div>
            <div className='text-ink-4'>When</div>
            <div className='text-ink'>{whenLabel(entry.occurredAt)}</div>
            {env && (
              <>
                <div className='text-ink-4'>Where</div>
                <div className='text-ink min-w-0 truncate'>
                  {env.projectName} ·{' '}
                  <span className={cn('font-mono', env.isDefault ? 'text-ink' : 'text-brand-text')}>
                    {env.name}
                  </span>
                </div>
              </>
            )}
            {entry.entityId && (
              <>
                <div className='text-ink-4'>Entity</div>
                <div className='text-ink min-w-0 truncate'>
                  {d.label && d.label !== entry.entityId.slice(0, 8) ? `${d.label} · ` : ''}
                  <span className='font-mono text-label' title={entry.entityId}>
                    {entry.entityId.slice(0, 8)}
                  </span>
                </div>
              </>
            )}
            {entry.gitCommitSha && (
              <>
                <div className='text-ink-4'>Commit</div>
                <div className='text-primary font-mono'>{entry.gitCommitSha.slice(0, 6)}</div>
              </>
            )}
            <div className='text-ink-4'>Event</div>
            <div className='text-ink min-w-0 truncate font-mono text-label' title={entry.action}>
              {event}
            </div>
          </div>
        </div>

        <div className='flex flex-col gap-3 px-[22px] py-4'>
          <div className='flex items-center justify-between'>
            <Eyebrow>
              Changes
              {before || after
                ? ` · ${changed.length} field${changed.length === 1 ? '' : 's'}`
                : ''}
            </Eyebrow>
            <div className='bg-sidebar flex gap-0.5 rounded-nav p-0.5 text-label'>
              {(
                [
                  ['diff', 'Diff'],
                  ['json', 'Full JSON']
                ] as const
              ).map(([v, l]) => (
                <button
                  key={v}
                  type='button'
                  onClick={() => setView(v)}
                  className={cn(
                    'rounded-tag px-2 py-0.5',
                    view === v ? 'bg-card text-ink font-medium' : 'text-ink-3'
                  )}
                >
                  {l}
                </button>
              ))}
            </div>
          </div>
          {entry.before == null && entry.after == null ? (
            <div className='text-ink-4 text-body'>No snapshot recorded for this event.</div>
          ) : view === 'json' ||
            (!before && entry.before != null) ||
            (!after && entry.after != null) ? (
            <div className='space-y-3'>
              {(['before', 'after'] as const).map((side) => (
                <div key={side}>
                  <div className='text-ink-4 mb-1 text-xs capitalize'>{side}</div>
                  <pre className='bg-surface-sunken text-ink-2 max-h-64 overflow-auto rounded-input p-3 font-mono text-label leading-normal'>
                    {entry[side] != null ? JSON.stringify(entry[side], null, 2) : '—'}
                  </pre>
                </div>
              ))}
            </div>
          ) : (
            <>
              {changed.length === 0 && (
                <div className='text-ink-4 text-body'>No field-level changes.</div>
              )}
              {changed.map((k) => (
                <div
                  key={k}
                  className='border-surface-sunken overflow-hidden rounded-input border text-meta'
                >
                  <div className='bg-surface-subtle border-surface-sunken text-ink-3 border-b px-3 py-2 font-mono text-label'>
                    {k}
                  </div>
                  {before && k in before && (
                    <div className='bg-danger-soft text-danger-text flex gap-2 px-3 py-2.5 leading-normal break-all'>
                      <span>−</span>
                      {fmt(before[k])}
                    </div>
                  )}
                  {after && k in after && (
                    <div className='bg-success-soft text-success-text flex gap-2 px-3 py-2.5 leading-normal break-all'>
                      <span>+</span>
                      {fmt(after[k])}
                    </div>
                  )}
                </div>
              ))}
              {unchanged.length > 0 && (
                <div className='text-ink-4 flex items-start gap-1.5 text-xs'>
                  <Icons.eyeOff size={15} className='shrink-0' />
                  <span>Unchanged fields hidden: {unchanged.join(', ')}</span>
                </div>
              )}
            </>
          )}
        </div>
      </div>
    </aside>
  );
}
