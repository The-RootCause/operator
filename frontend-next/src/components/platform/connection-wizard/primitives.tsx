'use client';

/**
 * Shared building blocks for the connection wizards' main panel and side panel, measured from the
 * design's computed styles. Every wizard step composes these so the
 * three wizards read as one system. Field look: 40px, 8px radius, `border-strong`, 13.5px text
 * (model limits, vector index); labels 12.5px/500 — `FieldLabel size='lg'` is the 13px/500
 * label used by the reranker and vector-index steps ("Model", "Collection name").
 */

import { Icon, type GlyphName } from '@/components/icons';
import { ProviderTile } from '@/components/icons/provider-tile';
import { cn } from '@/lib/utils';
import * as React from 'react';
import { ModelIcon } from '@/components/icons/model-icon';

/* ---------------------------------------------------------------------------------------------
 * Main panel heading — 22px/600 title, 13px ink-3 description, optional right-side badge.
 * ------------------------------------------------------------------------------------------- */
export function StepHeading({
  title,
  description,
  aside
}: {
  title: React.ReactNode;
  description?: React.ReactNode;
  aside?: React.ReactNode;
}) {
  return (
    <div className='flex items-end gap-4'>
      <div className='flex min-w-0 flex-1 flex-col gap-1.5'>
        <h2 className='text-stat tracking-snug font-semibold'>{title}</h2>
        {description && <p className='text-body text-ink-3'>{description}</p>}
      </div>
      {aside}
    </div>
  );
}

/** "5 of 5 checks passed" / "1 check failed" / "Reranked 50 in 142 ms" (the wizards' test steps). */
export function StatusBadge({ tone, children }: { tone: 'success' | 'danger' | 'neutral'; children: React.ReactNode }) {
  return (
    <div
      className={cn(
        'text-body flex shrink-0 items-center gap-2 rounded-input px-3 py-2 font-medium',
        // design green rgb(30,123,79)/rgb(230,244,236) — closest tokens success-text/success-soft (see report)
        tone === 'success' && 'bg-success-soft text-success-text',
        tone === 'danger' && 'bg-danger-soft text-danger-text',
        tone === 'neutral' && 'bg-surface-sunken text-ink-3'
      )}
    >
      <Icon name={tone === 'success' ? 'check_circle' : tone === 'danger' ? 'error' : 'pending'} size={18} />
      {children}
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------
 * Field anatomy
 * ------------------------------------------------------------------------------------------- */
export function FieldLabel({
  children,
  htmlFor,
  size = 'md',
  aside
}: {
  children: React.ReactNode;
  htmlFor?: string;
  size?: 'md' | 'lg';
  aside?: React.ReactNode;
}) {
  return (
    <div className='flex items-baseline justify-between gap-3'>
      <label htmlFor={htmlFor} className={cn('font-medium', size === 'lg' ? 'text-body' : 'text-meta')}>
        {children}
      </label>
      {aside}
    </div>
  );
}

export function FieldHelp({ children, tone = 'muted' }: { children: React.ReactNode; tone?: 'muted' | 'danger' | 'success' }) {
  return (
    <div
      className={cn(
        'text-xs',
        tone === 'muted' && 'text-ink-4',
        tone === 'danger' && 'text-danger',
        tone === 'success' && 'text-success-text'
      )}
    >
      {children}
    </div>
  );
}

export function Field({
  label,
  htmlFor,
  help,
  error,
  size,
  aside,
  children,
  className
}: {
  label?: React.ReactNode;
  htmlFor?: string;
  help?: React.ReactNode;
  error?: React.ReactNode;
  size?: 'md' | 'lg';
  aside?: React.ReactNode;
  children: React.ReactNode;
  className?: string;
}) {
  return (
    <div className={cn('flex min-w-0 flex-col gap-1.5', className)}>
      {label && (
        <FieldLabel htmlFor={htmlFor} size={size} aside={aside}>
          {label}
        </FieldLabel>
      )}
      {children}
      {error ? <FieldHelp tone='danger'>{error}</FieldHelp> : help ? <FieldHelp>{help}</FieldHelp> : null}
    </div>
  );
}

const boxBase =
  'bg-card border-border-strong flex h-10 w-full min-w-0 items-center rounded-input border px-3 text-body-lg transition-[border-color,box-shadow] focus-within:border-primary focus-within:ring-3 focus-within:ring-focus-ring';

/** 40px text input; `suffix` renders the design's unit ("tokens", "seconds", "from vector search"). */
export const TextInput = React.forwardRef<
  HTMLInputElement,
  Omit<React.InputHTMLAttributes<HTMLInputElement>, 'prefix'> & {
    suffix?: React.ReactNode;
    /** Leading adornment inside the box (e.g. a search glyph). */
    prefix?: React.ReactNode;
    mono?: boolean;
    invalid?: boolean;
    boxClassName?: string;
  }
>(function TextInput({ suffix, prefix, mono, invalid, className, boxClassName, ...props }, ref) {
  return (
    <div className={cn(boxBase, 'gap-2', invalid && 'border-danger', props.disabled && 'bg-surface-subtle', boxClassName)}>
      {prefix && <span className='text-ink-4 flex shrink-0'>{prefix}</span>}
      <input
        ref={ref}
        {...props}
        className={cn(
          'placeholder:text-ink-5 min-w-0 flex-1 bg-transparent outline-none disabled:cursor-not-allowed',
          mono && 'font-mono text-body',
          className
        )}
      />
      {suffix && <span className='text-ink-5 shrink-0 text-xs'>{suffix}</span>}
    </div>
  );
});

export interface SelectOption {
  value: string;
  label: React.ReactNode;
  /** Plain-text label for the native option (defaults to `label` when it's a string). */
  text?: string;
  provider?: string;
  /** Model id: shows its model-family logo (falls back to `provider`'s) instead of the provider tile. */
  model?: string;
  disabled?: boolean;
}

/**
 * 40px select. Visual is the design's box (optional 20px ProviderTile, text, expand_more 17 ink-4);
 * a transparent native `<select>` sits on top for behaviour + a11y.
 */
export function SelectBox({
  id,
  value,
  onChange,
  options,
  placeholder = 'Select…',
  mono,
  disabled,
  className
}: {
  id?: string;
  value: string | null;
  onChange: (value: string) => void;
  options: SelectOption[];
  placeholder?: string;
  mono?: boolean;
  disabled?: boolean;
  className?: string;
}) {
  const current = options.find((o) => o.value === value);
  return (
    <div className={cn(boxBase, 'relative gap-2.5', disabled && 'bg-surface-subtle', className)}>
      {current?.model ? (
        <ModelIcon model={current.model} provider={current.provider} size={20} />
      ) : (
        current?.provider && <ProviderTile provider={current.provider} size={20} />
      )}
      <span className={cn('min-w-0 flex-1 truncate', !current && 'text-ink-5', mono && 'font-mono text-body')}>
        {current ? current.label : placeholder}
      </span>
      <Icon name='expand_more' size={17} className='text-ink-4 shrink-0' />
      <select
        id={id}
        value={value ?? ''}
        disabled={disabled}
        onChange={(e) => onChange(e.target.value)}
        className='absolute inset-0 cursor-pointer opacity-0 disabled:cursor-not-allowed'
      >
        {!current && <option value=''>{placeholder}</option>}
        {options.map((o) => (
          <option key={o.value} value={o.value} disabled={o.disabled}>
            {o.text ?? (typeof o.label === 'string' ? o.label : o.value)}
          </option>
        ))}
      </select>
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------
 * Controls
 * ------------------------------------------------------------------------------------------- */

/** Segmented control (e.g. "Create new collection | Use existing", "Cosine | Dot product | Euclidean"). */
export function Segmented<T extends string>({
  value,
  onChange,
  options,
  fill = false,
  size = 'md',
  className
}: {
  value: T;
  onChange: (v: T) => void;
  options: { value: T; label: React.ReactNode; disabled?: boolean }[];
  /** Stretch items to equal widths across the full row (similarity). */
  fill?: boolean;
  size?: 'sm' | 'md';
  className?: string;
}) {
  return (
    <div
      role='radiogroup'
      className={cn(
        'bg-segmented-track flex gap-1 rounded-input p-[3px]',
        fill ? 'w-full' : 'w-fit',
        className
      )}
    >
      {options.map((o) => {
        const active = o.value === value;
        return (
          <button
            key={o.value}
            type='button'
            role='radio'
            aria-checked={active}
            disabled={o.disabled}
            onClick={() => onChange(o.value)}
            className={cn(
              'rounded-nav whitespace-nowrap transition-colors disabled:cursor-not-allowed disabled:opacity-50',
              size === 'md' ? 'text-body px-[15px] py-[7px]' : 'text-xs px-2 py-0.5',
              fill && 'flex-1',
              active ? 'bg-card text-ink shadow-sm font-medium' : 'text-ink-2 hover:text-ink'
            )}
          >
            {o.label}
          </button>
        );
      })}
    </div>
  );
}

/** 16px checkbox, 4px radius (model table, vector-index metadata "Filterable"). */
export function Checkbox({
  checked,
  onChange,
  disabled,
  label
}: {
  checked: boolean;
  onChange: (v: boolean) => void;
  disabled?: boolean;
  label: string;
}) {
  return (
    <button
      type='button'
      role='checkbox'
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      onClick={() => onChange(!checked)}
      className={cn(
        'flex size-4 shrink-0 items-center justify-center rounded-tag transition-colors disabled:cursor-not-allowed disabled:opacity-50',
        // unchecked border rgb(195,203,214) in the design — closest token border-strong (see report)
        checked ? 'bg-primary text-primary-foreground' : 'bg-card border-border-strong border'
      )}
    >
      {checked && <Icon name='check' size={13} />}
    </button>
  );
}

/** 34×20 switch (dialogs; vector-index "Keep each environment's data separate"). */
export function Toggle({
  checked,
  onChange,
  disabled,
  label
}: {
  checked: boolean;
  onChange: (v: boolean) => void;
  disabled?: boolean;
  label: string;
}) {
  return (
    <button
      type='button'
      role='switch'
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      onClick={() => onChange(!checked)}
      className={cn(
        'relative h-5 w-[34px] shrink-0 rounded-full transition-colors disabled:cursor-not-allowed disabled:opacity-50',
        checked ? 'bg-primary' : 'bg-border-strong'
      )}
    >
      <span
        className={cn(
          'bg-card absolute top-0.5 size-4 rounded-full shadow-xs transition-[left]',
          checked ? 'left-4' : 'left-0.5'
        )}
      />
    </button>
  );
}

/** Radio card (reranker model cards; dialog "Built-in / GitHub repo" choice cards). */
export function RadioCard({
  checked,
  onSelect,
  title,
  description,
  disabled,
  mono = true,
  className
}: {
  checked: boolean;
  onSelect: () => void;
  title: React.ReactNode;
  description?: React.ReactNode;
  disabled?: boolean;
  mono?: boolean;
  className?: string;
}) {
  return (
    <button
      type='button'
      role='radio'
      aria-checked={checked}
      disabled={disabled}
      onClick={onSelect}
      className={cn(
        'bg-card flex items-start gap-3 rounded-tile border px-4 py-3.5 text-left transition-[border-color,box-shadow] disabled:cursor-not-allowed disabled:opacity-60',
        checked ? 'border-primary ring-focus-ring ring-3' : 'border-border-strong hover:border-ink-6',
        className
      )}
    >
      <span
        className={cn(
          'mt-px flex size-4 shrink-0 items-center justify-center rounded-full border',
          checked ? 'border-primary bg-primary' : 'border-border-strong bg-card'
        )}
      >
        {checked && <span className='bg-card size-1.5 rounded-full' />}
      </span>
      <span className='flex min-w-0 flex-col gap-1'>
        <span className={cn('text-body-lg font-medium', mono && 'font-mono text-body')}>{title}</span>
        {description && <span className='text-meta text-ink-3'>{description}</span>}
      </span>
    </button>
  );
}

/* ---------------------------------------------------------------------------------------------
 * Cards, tables, callouts
 * ------------------------------------------------------------------------------------------- */

export function Card({ children, className }: { children: React.ReactNode; className?: string }) {
  return <div className={cn('bg-card border-border overflow-hidden rounded-card border', className)}>{children}</div>;
}

/** Table head cell: 11px/500 uppercase eyebrow, ink-5 on surface-subtle, 10px 12px padding. */
export const thCls = 'bg-surface-subtle text-ink-5 text-caption tracking-eyebrow px-3 py-2.5 text-left font-medium uppercase';
/** Body cell: 12px padding + hairline top border (design rgb(241,243,246) = surface-sunken). */
export const tdCls = 'border-surface-sunken border-t p-3 text-body';

/** Uppercase section eyebrow ("Limits for every request", "Checks"). */
export function SectionEyebrow({ children, className }: { children: React.ReactNode; className?: string }) {
  return <div className={cn('text-caption tracking-eyebrow text-ink-5 font-medium uppercase', className)}>{children}</div>;
}

export function WizardCallout({
  tone = 'info',
  icon,
  title,
  children,
  action,
  className
}: {
  tone?: 'info' | 'warning' | 'danger' | 'neutral';
  icon?: GlyphName;
  title?: React.ReactNode;
  children?: React.ReactNode;
  action?: React.ReactNode;
  className?: string;
}) {
  const ic: GlyphName = icon ?? (tone === 'danger' ? 'error' : tone === 'warning' ? 'warning' : 'info');
  return (
    <div
      className={cn(
        'flex items-start gap-3 rounded-tile border px-4 py-3.5',
        tone === 'info' && 'bg-card border-border',
        tone === 'neutral' && 'bg-surface-subtle border-border',
        tone === 'warning' && 'bg-warning-soft border-warning-border',
        tone === 'danger' && 'bg-danger-soft border-danger-border'
      )}
    >
      <Icon
        name={ic}
        size={18}
        className={cn(
          'mt-px shrink-0',
          tone === 'info' && 'text-primary',
          tone === 'neutral' && 'text-ink-4',
          tone === 'warning' && 'text-warning',
          tone === 'danger' && 'text-danger'
        )}
      />
      <div className={cn('flex min-w-0 flex-1 flex-col gap-1', className)}>
        {title && (
          <div className={cn('text-body font-semibold', tone === 'danger' && 'text-danger-text', tone === 'warning' && 'text-warning-text')}>
            {title}
          </div>
        )}
        {children && (
          <div
            className={cn(
              'text-body leading-normal',
              tone === 'danger' ? 'text-danger' : tone === 'warning' ? 'text-warning-text' : 'text-ink-3'
            )}
          >
            {children}
          </div>
        )}
      </div>
      {action}
    </div>
  );
}

/** Mono chip (env names, collection names). `tone='danger'` = design's red chip. */
export function MonoChip({ children, tone = 'neutral' }: { children: React.ReactNode; tone?: 'neutral' | 'danger' | 'brand' }) {
  return (
    <span
      className={cn(
        'text-label rounded-tag px-[7px] py-0.5 font-mono whitespace-nowrap',
        tone === 'neutral' && 'bg-segmented-track text-ink',
        tone === 'danger' && 'bg-danger-soft text-danger-text',
        tone === 'brand' && 'bg-brand-soft text-brand-text'
      )}
    >
      {children}
    </span>
  );
}

/* ---------------------------------------------------------------------------------------------
 * "This connection" side panel
 * ------------------------------------------------------------------------------------------- */

export function SummaryPanel({ children, title = 'This connection' }: { children: React.ReactNode; title?: React.ReactNode }) {
  return (
    <>
      <SectionEyebrow>{title}</SectionEyebrow>
      {children}
    </>
  );
}

export function SummaryRows({ children }: { children: React.ReactNode }) {
  return <div className='text-body flex flex-col gap-3'>{children}</div>;
}

export function SummaryRow({
  label,
  children,
  mono,
  tone
}: {
  label: React.ReactNode;
  children: React.ReactNode;
  mono?: boolean;
  /** `secret` = brand-text mono (design's `secrets.OPENAI_KEY`); `danger` = a failed check. */
  tone?: 'secret' | 'muted' | 'danger';
}) {
  return (
    <div className='flex items-baseline justify-between gap-3'>
      <span className='text-ink-4 shrink-0'>{label}</span>
      <span
        className={cn(
          'min-w-0 truncate text-right',
          (mono || tone === 'secret') && 'font-mono text-xs',
          tone === 'secret' && 'text-brand-text',
          tone === 'muted' && 'text-ink-5',
          tone === 'danger' && 'text-danger'
        )}
      >
        {children}
      </span>
    </div>
  );
}

export function SummaryDivider() {
  return <div className='bg-segmented-track h-px shrink-0' />;
}

/** Side-panel note: 12.5px/1.5 ink-2 with an 18px icon (brand `info` by default). */
export function SummaryNote({
  children,
  icon = 'info',
  tone = 'brand'
}: {
  children: React.ReactNode;
  icon?: GlyphName;
  tone?: 'brand' | 'danger' | 'muted' | 'success';
}) {
  return (
    <div className='text-meta text-ink-2 flex gap-2.5 leading-normal'>
      <Icon
        name={icon}
        size={18}
        className={cn(
          'shrink-0',
          tone === 'brand' && 'text-brand',
          tone === 'danger' && 'text-danger',
          tone === 'muted' && 'text-ink-4',
          tone === 'success' && 'text-success'
        )}
      />
      <div className='min-w-0'>{children}</div>
    </div>
  );
}
