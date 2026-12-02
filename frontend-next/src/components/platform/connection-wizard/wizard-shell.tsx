'use client';

/**
 * Full-page connection wizard frame (the Models & data wizards). Fills the
 * platform shell's main column (sidebar + topbar stay):
 *
 *   header   65px  back arrow · 30px ProviderTile · "Connect <Provider>" · type badge · "Step N of 4" · Cancel
 *   body          257px stepper | main panel (scrolls) | optional 313px "This connection" panel
 *   footer   65px  Back · hint · secondary · primary
 *
 * Responsive (that 3-column body is the 2xl/≥1536px layout only):
 *   < 2xl  stepper → horizontal step bar under the header (numbered pills, sub-labels as tooltips);
 *          side panel → "Summary" header button opening a right slide-over (closed by default);
 *          main panel takes the full width (it's an `@container`, so step tables fold by its width).
 *   < lg   header actions wrap under the title; the title always truncates on one line.
 *   < sm   step bar = "Step 2 of 4 · Models" + prev/next; footer actions stack full-width (still sticky).
 *
 * Purely presentational: each wizard (language model / reranker / vector DB / observability destination) owns its own state and
 * passes step defs, sub-labels (choices summary) and footer actions in. Exact px from the design's
 * computed styles; colours/radii/type via theme tokens only.
 */

import { Icon } from '@/components/icons';
import { ProviderTile } from '@/components/icons/provider-tile';
import { Sheet, SheetContent, SheetTitle } from '@/components/ui/sheet';
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip';
import { cn } from '@/lib/utils';
import * as React from 'react';

export interface WizardStepDef {
  key: string;
  label: string;
  /** Pending/active: the design's description ("Live prompt and checks"); completed: a summary of the choice ("Key verified · ••••9f2a"). */
  sublabel: React.ReactNode;
}

export type WizardStepState = 'completed' | 'active' | 'pending';

export interface ConnectionWizardShellProps {
  provider: string;
  /** "Connect OpenAI" by default; manage mode passes e.g. "Anthropic". */
  title: React.ReactNode;
  typeLabel: string;
  steps: WizardStepDef[];
  current: number;
  /** Highest step index reached; steps ≤ it (other than current) render completed and are clickable. */
  furthest: number;
  onStepSelect?: (index: number) => void;
  /** Header back arrow + Cancel (the caller wires the unsaved-changes guard). */
  onExit: () => void;
  exitLabel?: string;
  /** Accessible name of the header back arrow (where it leads). */
  backAriaLabel?: string;
  /** Title of the < 2xl summary slide-over (screen readers only). */
  summaryTitle?: string;
  sidePanel?: React.ReactNode;
  footer: React.ReactNode;
  children: React.ReactNode;
  /** Right of "Step N of 4" (e.g. a Delete action in manage mode). */
  headerExtra?: React.ReactNode;
}

export function ConnectionWizardShell({
  provider,
  title,
  typeLabel,
  steps,
  current,
  furthest,
  onStepSelect,
  onExit,
  exitLabel = 'Cancel',
  backAriaLabel = 'Back to Models & data',
  summaryTitle = 'Connection summary',
  sidePanel,
  footer,
  children,
  headerExtra
}: ConnectionWizardShellProps) {
  // < 2xl the "This connection" panel is a slide-over opened from the header (closed by default).
  const [summaryOpen, setSummaryOpen] = React.useState(false);
  const stepState = (i: number): WizardStepState => (i === current ? 'active' : i <= furthest ? 'completed' : 'pending');
  const selectable = (i: number) => !!onStepSelect && i <= furthest && i !== current;
  return (
    <div className='flex min-h-0 flex-1 flex-col'>
      {/* header: one 65px row; below lg the actions wrap under the (always one-line, truncating) title */}
      <div className='bg-card border-border flex min-h-[65px] shrink-0 flex-wrap items-center gap-x-3 gap-y-2 border-b px-4 py-3 md:px-8 lg:flex-nowrap lg:py-0'>
        <div className='flex min-w-0 flex-[1_1_240px] items-center gap-3'>
          <button
            type='button'
            onClick={onExit}
            aria-label={backAriaLabel}
            className='text-ink-4 hover:text-ink inline-flex shrink-0 transition-colors'
          >
            <Icon name='arrow_back' size={20} />
          </button>
          <ProviderTile provider={provider} size={30} />
          <h1 data-wizard-title className='text-mark tracking-snug min-w-0 truncate font-semibold whitespace-nowrap'>
            {title}
          </h1>
          <span className='bg-segmented-track text-ink-2 text-label hidden shrink-0 rounded-full px-2 py-0.5 whitespace-nowrap sm:inline'>
            {typeLabel}
          </span>
        </div>
        <div className='flex shrink-0 flex-wrap items-center gap-3 max-lg:ml-auto'>
          <span className='text-ink-4 hidden shrink-0 font-mono text-xs whitespace-nowrap sm:inline'>
            Step {current + 1} of {steps.length}
          </span>
          {sidePanel && (
            <button
              type='button'
              onClick={() => setSummaryOpen(true)}
              aria-haspopup='dialog'
              aria-expanded={summaryOpen}
              className='bg-card border-border-strong hover:bg-hover-wash text-body flex h-9 shrink-0 items-center gap-1.5 rounded-button border px-3 font-medium whitespace-nowrap transition-colors 2xl:hidden'
            >
              <Icon name='info' size={17} className='text-ink-4' />
              Summary
            </button>
          )}
          {headerExtra}
          <button
            type='button'
            onClick={onExit}
            className='bg-card border-border-strong hover:bg-hover-wash text-body flex h-9 shrink-0 items-center rounded-button border px-3 font-medium whitespace-nowrap transition-colors'
          >
            {exitLabel}
          </button>
        </div>
      </div>

      {/* < 2xl: horizontal step bar (pills ≥ sm, "Step N of M · Label" + prev/next below sm) */}
      <WizardStepBar steps={steps} current={current} stepState={stepState} selectable={selectable} onStepSelect={onStepSelect} />

      {/* body: 2xl = side rails (257 | main | 313); below, the main panel takes the full width */}
      <div className='flex min-h-0 flex-1'>
        <nav
          aria-label='Wizard steps'
          className='bg-card border-border hidden w-[257px] shrink-0 flex-col gap-1 border-r px-3.5 py-5 2xl:flex'
        >
          {steps.map((s, i) => (
            <WizardStepItem
              key={s.key}
              index={i}
              step={s}
              state={stepState(i)}
              onSelect={selectable(i) ? () => onStepSelect?.(i) : undefined}
            />
          ))}
        </nav>
        <div
          data-wizard-main
          className='@container flex min-w-0 flex-1 flex-col gap-[22px] overflow-x-hidden overflow-y-auto px-4 py-6 md:px-7 md:py-7 2xl:px-9'
        >
          {children}
        </div>
        {sidePanel && (
          <aside className='bg-card border-border hidden w-[313px] shrink-0 flex-col gap-4 overflow-y-auto border-l px-5 py-6 2xl:flex'>
            {sidePanel}
          </aside>
        )}
      </div>
      {sidePanel && (
        <Sheet open={summaryOpen} onOpenChange={setSummaryOpen}>
          <SheetContent side='right' className='bg-card gap-0'>
            <SheetTitle className='sr-only'>{summaryTitle}</SheetTitle>
            <div className='flex flex-col gap-4 overflow-y-auto px-5 pt-6 pb-6'>{sidePanel}</div>
          </SheetContent>
        </Sheet>
      )}

      {/* footer: sticky (outside the scrolling body); below sm the actions stack full-width, primary on top */}
      <div
        data-wizard-footer
        className='bg-card border-border flex shrink-0 items-center gap-3 border-t px-4 max-sm:flex-col-reverse max-sm:items-stretch max-sm:gap-2 max-sm:py-3 max-sm:[&>button]:w-full max-sm:[&>button]:justify-center sm:h-[65px] md:px-8'
      >
        {footer}
      </div>
    </div>
  );
}

function WizardStepBar({
  steps,
  current,
  stepState,
  selectable,
  onStepSelect
}: {
  steps: WizardStepDef[];
  current: number;
  stepState: (i: number) => WizardStepState;
  selectable: (i: number) => boolean;
  onStepSelect?: (index: number) => void;
}) {
  const prev = current - 1;
  const next = current + 1;
  return (
    <nav
      aria-label='Wizard steps'
      data-wizard-stepbar
      className='bg-card border-border flex h-[52px] shrink-0 items-center border-b px-4 md:px-8 2xl:hidden'
    >
      {/* < sm: compact "Step 2 of 4 · Models" with prev / next */}
      <div className='flex w-full min-w-0 items-center gap-2 sm:hidden'>
        <StepArrow icon='chevron_left' label='Previous step' disabled={prev < 0 || !selectable(prev)} onClick={() => onStepSelect?.(prev)} />
        <div className='text-body min-w-0 flex-1 truncate text-center' aria-current='step'>
          <span className='text-ink-4'>
            Step {current + 1} of {steps.length} ·{' '}
          </span>
          <span className='font-semibold'>{steps[current]?.label}</span>
        </div>
        <StepArrow
          icon='chevron_right'
          label='Next step'
          disabled={next >= steps.length || !selectable(next)}
          onClick={() => onStepSelect?.(next)}
        />
      </div>
      {/* ≥ sm: numbered pills, sub-labels as tooltips */}
      <ol className='hidden min-w-0 flex-1 items-center gap-1.5 overflow-x-auto [scrollbar-width:none] sm:flex'>
        {steps.map((s, i) => {
          const state = stepState(i);
          const canSelect = selectable(i);
          return (
            <li key={s.key} className='flex shrink-0 items-center gap-1.5'>
              {i > 0 && <span aria-hidden className={cn('h-px w-4 shrink-0 lg:w-8', i <= current ? 'bg-primary' : 'bg-border-strong')} />}
              <Tooltip>
                <TooltipTrigger
                  render={
                    <button
                      type='button'
                      aria-label={`Step ${i + 1}: ${s.label}`}
                      // aria-disabled, not disabled: a disabled button swallows the hover the tooltip needs
                      aria-disabled={!canSelect}
                      onClick={canSelect ? () => onStepSelect?.(i) : undefined}
                      aria-current={state === 'active' ? 'step' : undefined}
                      className={cn(
                        'text-body flex h-8 items-center gap-2 rounded-full py-1 pr-3 pl-1 whitespace-nowrap transition-colors aria-disabled:cursor-default',
                        state === 'active' && 'bg-primary-softer text-ink font-semibold',
                        state === 'completed' && 'text-ink font-medium',
                        state === 'pending' && 'text-ink-4',
                        canSelect && 'hover:bg-hover-wash cursor-pointer'
                      )}
                    />
                  }
                >
                  <span
                    className={cn(
                      'flex size-6 shrink-0 items-center justify-center rounded-full text-xs',
                      state === 'completed' && 'bg-primary text-primary-foreground',
                      state === 'active' && 'border-primary text-primary border-2 font-semibold',
                      state === 'pending' && 'border-border-strong text-ink-5 border'
                    )}
                  >
                    {state === 'completed' ? <Icon name='check' size={15} /> : i + 1}
                  </span>
                  {s.label}
                </TooltipTrigger>
                {s.sublabel ? <TooltipContent side='bottom'>{s.sublabel}</TooltipContent> : null}
              </Tooltip>
            </li>
          );
        })}
      </ol>
    </nav>
  );
}

function StepArrow({
  icon,
  label,
  disabled,
  onClick
}: {
  icon: 'chevron_left' | 'chevron_right';
  label: string;
  disabled: boolean;
  onClick: () => void;
}) {
  return (
    <button
      type='button'
      aria-label={label}
      disabled={disabled}
      onClick={onClick}
      className='text-ink-2 hover:bg-hover-wash border-border-strong flex size-8 shrink-0 items-center justify-center rounded-button border transition-colors disabled:opacity-40'
    >
      <Icon name={icon} size={18} />
    </button>
  );
}

function WizardStepItem({
  index,
  step,
  state,
  onSelect
}: {
  index: number;
  step: WizardStepDef;
  state: WizardStepState;
  onSelect?: () => void;
}) {
  const Tag = onSelect ? 'button' : 'div';
  return (
    <Tag
      type={onSelect ? 'button' : undefined}
      onClick={onSelect}
      aria-current={state === 'active' ? 'step' : undefined}
      className={cn(
        'flex gap-3 rounded-input px-3 py-2.5 text-left',
        // design: rgb(240,245,254) — closest token primary-softer (#f5f8fe), see report
        state === 'active' && 'bg-primary-softer',
        onSelect && 'hover:bg-hover-wash cursor-pointer transition-colors'
      )}
    >
      <span
        className={cn(
          'flex size-6 shrink-0 items-center justify-center rounded-full text-xs',
          state === 'completed' && 'bg-primary text-primary-foreground',
          state === 'active' && 'border-primary text-primary border-2 font-semibold',
          state === 'pending' && 'border-border-strong text-ink-5 border'
        )}
      >
        {state === 'completed' ? <Icon name='check' size={15} /> : index + 1}
      </span>
      <span className='flex min-w-0 flex-col gap-0.5'>
        <span
          className={cn(
            'text-body',
            state === 'completed' && 'font-medium',
            state === 'active' && 'font-semibold',
            state === 'pending' && 'text-ink-2'
          )}
        >
          {step.label}
        </span>
        <span
          className={cn(
            'text-label truncate',
            state === 'completed' && 'text-ink-4',
            state === 'active' && 'text-ink-2',
            state === 'pending' && 'text-ink-5'
          )}
        >
          {step.sublabel}
        </span>
      </span>
    </Tag>
  );
}

/* ---------------------------------------------------------------------------------------------
 * Footer pieces
 * ------------------------------------------------------------------------------------------- */

export function WizardFooter({
  onBack,
  backLabel = 'Back',
  hint,
  secondary,
  primary
}: {
  onBack?: () => void;
  backLabel?: string;
  hint?: React.ReactNode;
  secondary?: React.ReactNode;
  primary: React.ReactNode;
}) {
  return (
    <>
      {onBack ? (
        <SecondaryButton onClick={onBack} icon='arrow_back' size='lg'>
          {backLabel}
        </SecondaryButton>
      ) : (
        <span className='max-sm:hidden' />
      )}
      <div className='flex-1 max-sm:hidden' />
      {/* (footer is flex-col-reverse below sm: order-last puts the hint on top) */}
      {hint && <div className='text-meta text-ink-4 max-sm:order-last max-sm:text-center'>{hint}</div>}
      {secondary}
      {primary}
    </>
  );
}

export function PrimaryButton({
  children,
  onClick,
  disabled,
  loading,
  icon = 'arrow_forward',
  iconPosition = 'end',
  tone = 'primary',
  type = 'button'
}: {
  children: React.ReactNode;
  onClick?: () => void;
  disabled?: boolean;
  loading?: boolean;
  icon?: React.ComponentProps<typeof Icon>['name'] | null;
  iconPosition?: 'start' | 'end';
  /** `primary` blue (footer CTA) · `inverse` ink (design's "Run again" / "Run"). */
  tone?: 'primary' | 'inverse';
  type?: 'button' | 'submit';
}) {
  const ic = loading ? (
    <Icon name='progress_activity' size={17} className='animate-spin' />
  ) : icon ? (
    <Icon name={icon} size={17} />
  ) : null;
  return (
    <button
      type={type}
      onClick={onClick}
      disabled={disabled || loading}
      className={cn(
        'text-body flex h-9 shrink-0 items-center gap-1.5 rounded-button px-4 font-medium whitespace-nowrap transition-colors',
        tone === 'primary'
          ? 'bg-primary text-primary-foreground hover:bg-primary-hover disabled:bg-primary disabled:opacity-30'
          : 'bg-inverse text-inverse-foreground hover:opacity-90 disabled:opacity-40',
        'disabled:cursor-not-allowed'
      )}
    >
      {iconPosition === 'start' && ic}
      {children}
      {iconPosition === 'end' && ic}
    </button>
  );
}

export function SecondaryButton({
  children,
  onClick,
  disabled,
  icon,
  size = 'md',
  tone = 'default',
  className
}: {
  children: React.ReactNode;
  onClick?: () => void;
  disabled?: boolean;
  icon?: React.ComponentProps<typeof Icon>['name'];
  /** `lg` = the footer's 38px Back; `md` = 36px; `sm` = 32px inline actions. */
  size?: 'sm' | 'md' | 'lg';
  tone?: 'default' | 'danger';
  className?: string;
}) {
  return (
    <button
      type='button'
      onClick={onClick}
      disabled={disabled}
      className={cn(
        'text-body flex shrink-0 items-center gap-1.5 rounded-button border px-3.5 font-medium whitespace-nowrap transition-colors disabled:cursor-not-allowed disabled:opacity-50',
        size === 'lg' ? 'h-[38px]' : size === 'md' ? 'h-9' : 'h-8 px-3',
        tone === 'danger'
          ? 'bg-card border-danger-border text-danger hover:bg-danger-soft'
          : 'bg-card border-border-strong hover:bg-hover-wash',
        className
      )}
    >
      {icon && <Icon name={icon} size={17} />}
      {children}
    </button>
  );
}
