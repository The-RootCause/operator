/**
 * Agent Platform design-system primitives (2026-11 redesign — the "Agent Platform Redesign" design
 * canvas). Small presentational building blocks that recur on nearly every screen of the canvas;
 * pages compose these with Tailwind utilities (see the color utilities registered in
 * `styles/globals.css` — `text-ink-4`, `bg-surface-subtle`, `bg-brand-soft`, …) and antd
 * components (themed centrally in `components/layout/lobe-antd-provider.tsx`).
 *
 * Pure presentation — no data fetching, no business logic.
 */
import { cn } from '@/lib/utils';
import type * as React from 'react';

/* ------------------------------------------------------------------------------------------------
 * SectionCard — white, 12px radius, 1px border card with an optional 52px header row (15px/500
 * title on the left, a link-styled action on the right, hairline divider beneath). Matches the
 * "Model"/"Instructions"/"Tools" cards, "Open change requests"/"Activity", etc.
 * --------------------------------------------------------------------------------------------- */
export function SectionCard({
  title,
  description,
  action,
  children,
  className,
  bodyClassName,
  flush = false,
  tone = 'default'
}: {
  title?: React.ReactNode;
  description?: React.ReactNode;
  action?: React.ReactNode;
  children?: React.ReactNode;
  className?: string;
  bodyClassName?: string;
  /** No body padding — for tables/lists that run edge to edge inside the card. */
  flush?: boolean;
  tone?: 'default' | 'inverse';
}) {
  return (
    <section
      className={cn(
        'flex min-w-0 flex-col overflow-hidden rounded-card border',
        tone === 'inverse'
          ? 'bg-inverse text-inverse-foreground border-inverse-border'
          : 'bg-card text-card-foreground border-border',
        className
      )}
    >
      {(title || action) && (
        <header
          className={cn(
            'flex min-h-topbar items-center justify-between gap-3 border-b px-5 py-3',
            tone === 'inverse' ? 'border-inverse-border' : 'border-border'
          )}
        >
          <div className='min-w-0'>
            {title && <h3 className='truncate text-title leading-5 font-medium'>{title}</h3>}
            {description && <div className='text-ink-4 mt-0.5 text-xs'>{description}</div>}
          </div>
          {action && <div className='flex shrink-0 items-center gap-3 text-body'>{action}</div>}
        </header>
      )}
      <div className={cn('min-w-0 flex-1', !flush && 'p-5', bodyClassName)}>{children}</div>
    </section>
  );
}

/** Link-styled action for a SectionCard header ("Customize settings", "+ Grant tool", "View all"). */
export function CardLink({
  children,
  onClick,
  href,
  disabled
}: {
  children: React.ReactNode;
  onClick?: () => void;
  href?: string;
  disabled?: boolean;
}) {
  const cls = cn(
    'text-primary hover:text-primary-hover inline-flex items-center gap-1 text-body font-medium transition-colors',
    disabled && 'pointer-events-none opacity-50'
  );
  if (href) {
    return (
      <a href={href} className={cls}>
        {children}
      </a>
    );
  }
  return (
    <button type='button' onClick={onClick} disabled={disabled} className={cls}>
      {children}
    </button>
  );
}

/* ------------------------------------------------------------------------------------------------
 * Pill — the canvas's small rounded status/label chip. Tones map 1:1 to the design's tinted
 * pills: neutral (Draft, HTTP), primary (Canary, info), brand (Main, Feature, Production on dark),
 * success (Published, Ready, Healthy), warning (1 conflict, waiting), danger (Failed, errored).
 * --------------------------------------------------------------------------------------------- */
export type PillTone = 'neutral' | 'primary' | 'brand' | 'success' | 'warning' | 'danger' | 'inverse';

const PILL_TONES: Record<PillTone, string> = {
  neutral: 'bg-surface-sunken text-ink-3',
  primary: 'bg-primary-soft text-primary-text',
  brand: 'bg-brand-soft text-brand-text',
  success: 'bg-success-soft text-success-text',
  warning: 'bg-warning-soft text-warning-text',
  danger: 'bg-danger-soft text-danger-text',
  inverse: 'bg-inverse text-inverse-foreground'
};

export function Pill({
  tone = 'neutral',
  icon,
  children,
  className,
  mono = false,
  shape = 'pill'
}: {
  tone?: PillTone;
  icon?: React.ReactNode;
  children: React.ReactNode;
  className?: string;
  mono?: boolean;
  /** `pill` = fully rounded (the design's 999px pills); `badge` = the 5px small badge. */
  shape?: 'pill' | 'badge';
}) {
  return (
    <span
      className={cn(
        'inline-flex h-[22px] shrink-0 items-center gap-1 px-2 text-label leading-none font-medium whitespace-nowrap',
        shape === 'badge' ? 'rounded-badge' : 'rounded-full',
        mono && 'font-mono text-caption',
        PILL_TONES[tone],
        className
      )}
    >
      {icon}
      {children}
    </span>
  );
}

/** Square-tile radius by size, as measured in the design (20–22 → 5, 26–28 → 6, 30–32 → 8,
 *  40 → 10, 44 → 11, 48 → 12). */
function tileRadius(size: number) {
  if (size <= 22) return 'rounded-badge';
  if (size <= 28) return 'rounded-nav';
  if (size <= 36) return 'rounded-input';
  if (size <= 40) return 'rounded-tile';
  if (size <= 44) return 'rounded-avatar';
  return 'rounded-card';
}

/* ------------------------------------------------------------------------------------------------
 * IconTile — rounded-square icon holder (agent rows, project tile, tool rows).
 * --------------------------------------------------------------------------------------------- */
export function IconTile({
  children,
  tone = 'neutral',
  size = 32,
  className
}: {
  children: React.ReactNode;
  tone?: PillTone;
  size?: number;
  className?: string;
}) {
  return (
    <span
      className={cn('inline-flex shrink-0 items-center justify-center', tileRadius(size), PILL_TONES[tone], className)}
      style={{ width: size, height: size }}
    >
      {children}
    </span>
  );
}

/* ------------------------------------------------------------------------------------------------
 * Mono — inline JetBrains Mono text (slugs, branch names, ids, yaml paths). `chip` adds the
 * bordered key-chip look used for param chips ("orderId · agent decides") in the agent editor and tool parameters.
 * --------------------------------------------------------------------------------------------- */
export function Mono({
  children,
  chip = false,
  className,
  title
}: {
  children: React.ReactNode;
  chip?: boolean;
  className?: string;
  title?: string;
}) {
  return (
    <span
      title={title}
      className={cn(
        'font-mono text-xs',
        chip && 'border-border bg-surface-subtle text-ink-2 inline-flex items-center rounded-tag border px-1.5 py-0.5 text-label',
        className
      )}
    >
      {children}
    </span>
  );
}

/* ------------------------------------------------------------------------------------------------
 * Callout — full-width tinted banner (the "Refund Assistant isn't reachable yet" info strip in
 * the agents list, the "OpenAI rejected this key" danger strip in the agent editor).
 * --------------------------------------------------------------------------------------------- */
export function Callout({
  tone = 'primary',
  icon,
  children,
  action,
  className
}: {
  tone?: 'primary' | 'warning' | 'danger' | 'success' | 'neutral';
  icon?: React.ReactNode;
  children: React.ReactNode;
  action?: React.ReactNode;
  className?: string;
}) {
  const tones = {
    primary: 'bg-primary-softer text-primary-text border-primary-border/60',
    warning: 'bg-warning-soft text-warning-text border-warning-border',
    danger: 'bg-danger-soft text-danger-text border-danger-border',
    success: 'bg-success-soft text-success-text border-success-border',
    neutral: 'bg-surface-subtle text-ink-3 border-border'
  } as const;
  return (
    <div className={cn('flex items-center gap-3 rounded-tile border px-4 py-3 text-body', tones[tone], className)}>
      {icon && <span className='flex shrink-0'>{icon}</span>}
      <div className='min-w-0 flex-1'>{children}</div>
      {action && <div className='shrink-0 font-medium'>{action}</div>}
    </div>
  );
}

/* ------------------------------------------------------------------------------------------------
 * StickyBar — the dark "N unsaved changes · Discard · Save" bar pinned to the bottom of an editor.
 * Purely layout: callers pass the real dirty-state text and real buttons.
 * --------------------------------------------------------------------------------------------- */
export function StickyBar({ children, className }: { children: React.ReactNode; className?: string }) {
  return (
    <div
      className={cn(
        'bg-inverse text-inverse-foreground sticky bottom-4 z-10 mt-4 flex items-center gap-2 rounded-card px-4 py-3 shadow-xl sm:gap-4 sm:px-5',
        className
      )}
    >
      {children}
    </div>
  );
}

/* ------------------------------------------------------------------------------------------------
 * Eyebrow — 11px uppercase tracked label (section labels, table-like column headers).
 * --------------------------------------------------------------------------------------------- */
export function Eyebrow({ children, className }: { children: React.ReactNode; className?: string }) {
  return <div className={cn('ap-eyebrow', className)}>{children}</div>;
}

/* ------------------------------------------------------------------------------------------------
 * StatTile — compact metric block (environment overview, tool runs, org overview).
 * --------------------------------------------------------------------------------------------- */
export function StatTile({
  label,
  value,
  hint,
  className
}: {
  label: React.ReactNode;
  value: React.ReactNode;
  hint?: React.ReactNode;
  className?: string;
}) {
  return (
    <div className={cn('bg-card border-border rounded-card border px-5 py-4', className)}>
      <div className='ap-eyebrow'>{label}</div>
      <div className='text-ink mt-2 text-stat leading-7 font-semibold tracking-snug'>{value}</div>
      {hint && <div className='text-ink-4 mt-1 text-xs'>{hint}</div>}
    </div>
  );
}

/* ------------------------------------------------------------------------------------------------
 * SubNav — horizontal underline tabs used as in-page sub-navigation (tool sub-pages,
 * transcript/trace, settings). Render-prop-free: callers pass items with
 * `active` + either `href` (rendered by `renderLink`, e.g. next/link) or `onClick`.
 * --------------------------------------------------------------------------------------------- */
export interface SubNavItem {
  key: string;
  label: React.ReactNode;
  count?: React.ReactNode;
  active?: boolean;
  onClick?: () => void;
}

export function SubNav({ items, className }: { items: SubNavItem[]; className?: string }) {
  return (
    <nav className={cn('border-border flex items-center gap-6 border-b max-lg:overflow-x-auto max-lg:[scrollbar-width:none]', className)}>
      {items.map((it) => (
        <button
          key={it.key}
          type='button'
          onClick={it.onClick}
          className={cn(
            '-mb-px flex shrink-0 items-center gap-1.5 border-b-2 pt-1 pb-2.5 text-body whitespace-nowrap transition-colors',
            it.active
              ? 'border-ink text-ink font-medium'
              : 'text-ink-4 hover:text-ink border-transparent'
          )}
        >
          {it.label}
          {it.count != null && <span className='text-ink-5 font-mono text-caption'>{it.count}</span>}
        </button>
      ))}
    </nav>
  );
}
