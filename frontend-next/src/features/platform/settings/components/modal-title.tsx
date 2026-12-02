import type { PillTone } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import type { ModalProps } from 'antd';
import type * as React from 'react';

/**
 * The design's dialog chrome ("Dialogs"), shared by this design pass's own areas only —
 * variables, webhooks, API keys, model configs, knowledge base, GitHub App. Lives here (not in
 * `components/platform/`) for that reason.
 *
 * - `ModalTitle`: 40px/10px-radius tinted icon tile (22px glyph), 18px/600 title, 13px muted
 *   subtitle, 14px gap — passed as an antd `Modal`'s `title`.
 * - `ModalFooter`: optional muted hint/link on the left, buttons on the right.
 * - `DIALOG_STYLES`: spread as `styles={DIALOG_STYLES}` on the antd `Modal` — header `22px 24px 0`,
 *   body `20px 24px`, and a full-bleed footer bar (`14px 24px`, top divider, subtle surface). The
 *   Modal's radius/shadow are themed centrally (lobe-antd-provider).
 */
const TILE: Record<PillTone, string> = {
  neutral: 'bg-surface-sunken text-ink-3',
  primary: 'bg-primary-soft text-primary',
  brand: 'bg-brand-soft text-brand',
  success: 'bg-success-soft text-success',
  warning: 'bg-warning-soft text-warning',
  danger: 'bg-danger-soft text-danger',
  inverse: 'bg-inverse text-inverse-foreground'
};

export function ModalTitle({
  icon,
  title,
  description,
  tone = 'primary'
}: {
  icon: React.ReactNode;
  title: React.ReactNode;
  description?: React.ReactNode;
  tone?: PillTone;
}) {
  return (
    <div className='flex items-start gap-3.5 pr-7'>
      <span className={cn('inline-flex size-10 shrink-0 items-center justify-center rounded-tile', TILE[tone])}>
        {icon}
      </span>
      <div className='flex min-w-0 flex-1 flex-col gap-1'>
        <div className='text-ink truncate text-lg font-semibold'>{title}</div>
        {description && <div className='text-ink-3 text-body font-normal'>{description}</div>}
      </div>
    </div>
  );
}

/** Dialog footer: optional muted hint on the left ("You can still save it and fix the key later."), buttons on the right. */
export function ModalFooter({ hint, children }: { hint?: React.ReactNode; children: React.ReactNode }) {
  return (
    <div className='flex items-center justify-between gap-3'>
      <div className='text-ink-4 min-w-0 flex-1 text-left text-xs'>{hint}</div>
      <div className='flex shrink-0 items-center gap-2'>{children}</div>
    </div>
  );
}

export const DIALOG_STYLES: ModalProps['styles'] = {
  container: { padding: 0, overflow: 'hidden' },
  header: { padding: '22px 24px 0', margin: 0 },
  body: { padding: '20px 24px' },
  footer: {
    padding: '14px 24px',
    margin: 0,
    borderTop: '1px solid var(--surface-sunken)',
    background: 'var(--surface-subtle)'
  }
};
