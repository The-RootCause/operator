'use client';

/**
 * Step 2 — "Which models should agents use?". Search + kind chips, model table
 * (checkbox · id · kind · context · role) that scrolls inside its own box with a sticky header,
 * request limits and the fallback select.
 *
 * Gateways list 40–200+ models, so the design's "Show N more models" collapse was replaced by
 * scrolling + search: the table body is capped to roughly the main panel's height (see TABLE_MAX_H;
 * the panel itself scrolls to the limits below) and filtering only changes what's displayed, never
 * the selection.
 */

import { Icon } from '@/components/icons';
import { providerName } from '@/components/icons/provider-tile';
import {
  Card,
  Checkbox,
  Field,
  SectionEyebrow,
  Segmented,
  SelectBox,
  StepHeading,
  TextInput,
  Toggle,
  type SelectOption
} from '@/components/platform/connection-wizard/primitives';
import type { ModelConfigOption } from '@/features/platform/connections/api/service';
import {
  MODEL_KIND_LABELS,
  type DiscoveredModel,
  type ModelLimits,
  type ModelSelection
} from '@/features/platform/connections/types';
import { cn } from '@/lib/utils';
import * as React from 'react';
import { filterModels, KIND_FILTERS, type KindFilter } from './filter-models';
import { fallbackNote, formatContext, formatInt, isChatKind, promptCacheSupport } from './state';
import { ModelIcon } from '@/components/icons/model-icon';

/**
 * MODEL is the one flexible column (the widest) and is never scrolled away: the table
 * never scrolls sideways. It folds by its OWN width (the Card is an `@container`), not the viewport,
 * since the sidebar and wizard rails change the room it gets:
 *   ≥ 672px  checkbox · MODEL · KIND 104.5 · CONTEXT 80 · ROLE 146.5   (design widths)
 *   ≥ 448px  checkbox · MODEL (+ muted "Chat · 128K" line) · ROLE 146.5
 *   < 448px  checkbox · MODEL (wraps, + "Chat · 128K · Default chat" line) · ROLE as a 40px star button
 * ROLE fits "Default embedding", so toggling/hovering never shifts the columns.
 */
const GRID =
  'grid grid-cols-[44px_minmax(0,1fr)_40px] @md:grid-cols-[44px_minmax(0,1fr)_146.5px] @2xl:grid-cols-[44px_minmax(0,1fr)_104.5px_80px_146.5px] items-center';
const cell = 'border-surface-sunken flex min-h-[42px] min-w-0 items-center self-stretch border-t';
/** Only in the full 5-column layout. */
const wideOnly = 'hidden @2xl:flex';
// Sticky inside the table's scroll box (z above the rows' checkboxes).
const head =
  'sticky top-0 z-10 flex h-[34px] items-center bg-surface-subtle text-ink-5 text-caption tracking-eyebrow px-3 py-2.5 font-medium uppercase';
/**
 * The table body's scroll box: the viewport minus the wizard chrome above/below it (topbar, wizard
 * header + sticky footer, panel padding, step heading, search row ≈ 400px; + the step bar below
 * 2xl), never under ~5 rows.
 * A viewport-based cap rather than flex-shrink: shrinking collapsed short lists (an empty search)
 * whenever the limits section below made the panel overflow.
 */
/** Below 2xl the wizard's 52px step bar sits above the panel too. */
const TABLE_MAX_H = 'max-h-[max(260px,calc(100dvh-452px))] 2xl:max-h-[max(260px,calc(100dvh-400px))]';

export const NO_FALLBACK = '__none__';

/** Ollama and OpenAI-compatible share one runtime path (and migrated Ollama rows are stored as OPENAI_COMPATIBLE). */
function providerFamily(provider: string) {
  return provider === 'OLLAMA' ? 'OPENAI_COMPATIBLE' : provider;
}

/**
 * Chat models of OTHER connections this one can fall back to, labelled by their real connection
 * name ("Ollama (local) · llama3.3"). "No fallback" comes first: it's the default.
 */
export function fallbackOptions(
  options: ModelConfigOption[],
  provider: string,
  connectionId: string | null
): SelectOption[] {
  return [
    { value: NO_FALLBACK, label: 'No fallback' },
    ...options
      .filter(
        (o) =>
          o.kind === 'CHAT' &&
          (connectionId ? o.connectionId !== connectionId : o.provider !== provider)
      )
      .map((o) => ({
        value: o.modelConfigId,
        label: `${o.connectionName} · ${o.modelId}${fallbackNote(o)}`,
        provider: o.provider,
        model: o.modelId
      }))
  ];
}

/**
 * The fallback a NEW connection starts with: none, unless the project's default chat model lives on
 * another provider's connection whose last test passed (preselecting the first listed
 * model picked one that wasn't installed and made the test hang). Same-family endpoints (an Ollama
 * wizard and the migrated "OpenAI-compatible" Ollama connection) are usually the same server, so
 * they're never preselected either: when that server is down, both are.
 */
export function defaultFallbackId(
  options: ModelConfigOption[],
  provider: string,
  connectionId: string | null
): string | null {
  const candidate = options.find(
    (o) =>
      o.kind === 'CHAT' &&
      o.role === 'DEFAULT_CHAT' &&
      o.healthy === true &&
      o.connectionId !== connectionId &&
      providerFamily(o.provider) !== providerFamily(provider)
  );
  return candidate?.modelConfigId ?? null;
}

export function ModelsStep({
  provider,
  list,
  total,
  models,
  onModelsChange,
  limits,
  onLimitsChange,
  fallbackId,
  onFallbackChange,
  fallbacks,
  keyless = false,
  otherDefaults = []
}: {
  provider: string;
  list: DiscoveredModel[];
  total: number;
  models: ModelSelection[];
  onModelsChange: (next: ModelSelection[]) => void;
  limits: ModelLimits;
  onLimitsChange: (next: ModelLimits) => void;
  fallbackId: string | null;
  onFallbackChange: (id: string | null) => void;
  fallbacks: SelectOption[];
  /** No key in use (Ollama, an open OpenAI-compatible endpoint): copy talks about the endpoint, not a key. */
  keyless?: boolean;
  /** Project defaults held by other connections ("Default chat: Ollama (local) · llama3.3"). */
  otherDefaults?: string[];
}) {
  const [query, setQuery] = React.useState('');
  const [kind, setKind] = React.useState<KindFilter>('ALL');
  const sel = React.useMemo(() => new Map(models.map((m) => [m.id, m])), [models]);
  const visible = React.useMemo(() => filterModels(list, query, kind), [list, query, kind]);
  const filtered = query.trim() !== '' || kind !== 'ALL';
  const enabledCount = models.filter((m) => m.enabled).length;
  const clear = () => {
    setQuery('');
    setKind('ALL');
  };
  const name = providerName(provider);

  const toggle = (id: string, enabled: boolean) =>
    onModelsChange(models.map((m) => (m.id === id ? { ...m, enabled } : m)));
  const makeDefault = (id: string, role: 'DEFAULT_CHAT' | 'DEFAULT_EMBEDDING') =>
    onModelsChange(
      models.map((m) => (m.id === id ? { ...m, role } : m.role === role ? { ...m, role: null } : m))
    );

  return (
    <>
      <StepHeading
        title='Which models should agents use?'
        description={`${keyless ? 'This endpoint serves' : 'Your key can reach'} ${total} model${total === 1 ? '' : 's'}. Turn on only the ones you want people to pick from.`}
      />

      <div className='flex shrink-0 flex-col gap-2.5'>
        <div className='flex shrink-0 flex-wrap items-center gap-2.5'>
          <TextInput
            type='search'
            aria-label='Search models'
            placeholder='Search models'
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Escape' && query) {
                e.preventDefault();
                e.stopPropagation();
                setQuery('');
              }
            }}
            prefix={<Icon name='search' size={17} />}
            suffix={
              query ? (
                <button
                  type='button'
                  aria-label='Clear search'
                  onClick={() => setQuery('')}
                  className='text-ink-4 hover:text-ink flex'
                >
                  <Icon name='close' size={16} />
                </button>
              ) : undefined
            }
            className='[&::-webkit-search-cancel-button]:hidden'
            boxClassName='min-w-[220px] flex-1'
          />
          <Segmented value={kind} onChange={setKind} options={KIND_FILTERS} size='sm' />
          <span className='text-ink-4 text-meta ml-auto whitespace-nowrap' aria-live='polite'>
            {filtered ? `${visible.length} of ${list.length}` : list.length} model{list.length === 1 ? '' : 's'}
            {' · '}
            {enabledCount} on
          </span>
        </div>
        <Card className='@container'>
          <div
            className={cn(GRID, TABLE_MAX_H, 'text-body overflow-x-hidden overflow-y-auto overscroll-contain')}
            aria-label='Detected models'
          >
            <div className={cn(head, 'pr-0 pl-4')} />
            <div className={head}>Model</div>
            <div className={cn(head, wideOnly)}>Kind</div>
            <div className={cn(head, wideOnly)}>Context</div>
            <div className={cn(head, 'max-@md:px-0 max-@md:justify-center')}>
              <span className='@md:hidden' aria-label='Role' title='Role'>
                <Icon name='star' size={14} />
              </span>
              <span className='hidden @md:inline'>Role</span>
            </div>
            {visible.map((m) => {
              const s = sel.get(m.id);
              const on = !!s?.enabled;
              const chat = isChatKind(m.kind);
              return (
                <React.Fragment key={m.id}>
                  <div className={cn(cell, 'py-3 pl-4')}>
                    <Checkbox checked={on} onChange={(v) => toggle(m.id, v)} label={`Use ${m.id}`} />
                  </div>
                  <div className={cn(cell, 'items-center gap-2.5 px-3 py-2')} title={m.id}>
                    <ModelIcon model={m.id} provider={provider} size={22} className='hidden @md:inline-flex' />
                    <div className='flex min-w-0 flex-1 flex-col items-stretch justify-center gap-0.5'>
                      <span
                        data-model-id
                        // < @md long gateway ids wrap (up to 2 lines) instead of truncating to a stub
                        className={cn(
                          'text-meta line-clamp-2 font-mono break-all @md:truncate @md:break-normal @md:whitespace-nowrap',
                          on ? 'font-medium' : 'text-ink-2'
                        )}
                      >
                        {m.id}
                      </span>
                      <span className='text-label text-ink-4 truncate whitespace-nowrap @2xl:hidden'>
                        {MODEL_KIND_LABELS[m.kind]} · {formatContext(m.contextTokens)}
                        {on && s?.role && (
                          <span className='text-primary-text @md:hidden'>
                            {' · '}
                            {s.role === 'DEFAULT_CHAT' ? 'Default chat' : 'Default embedding'}
                          </span>
                        )}
                      </span>
                    </div>
                  </div>
                  <div className={cn(cell, wideOnly, 'text-ink-2 p-3 whitespace-nowrap')}>{MODEL_KIND_LABELS[m.kind]}</div>
                  <div className={cn(cell, wideOnly, 'text-ink-2 p-3 font-mono text-xs whitespace-nowrap')}>
                    {formatContext(m.contextTokens)}
                  </div>
                  <div className={cn(cell, 'justify-center @md:justify-start @md:p-3')}>
                    <RoleCell
                      on={on}
                      role={s?.role ?? null}
                      chat={chat}
                      onMakeDefault={() =>
                        makeDefault(m.id, chat ? 'DEFAULT_CHAT' : 'DEFAULT_EMBEDDING')
                      }
                    />
                  </div>
                </React.Fragment>
              );
            })}
          </div>
          {visible.length === 0 && (
            <div className='border-surface-sunken text-body text-ink-4 flex items-center gap-3 border-t px-4 py-5'>
              <Icon name='search' size={17} className='text-ink-5' />
              <span className='min-w-0 flex-1 truncate'>
                {query.trim() ? `No models match “${query.trim()}”` : 'No models of this kind'}
              </span>
              <button type='button' onClick={clear} className='text-meta text-primary font-medium hover:underline'>
                Clear
              </button>
            </div>
          )}
        </Card>
      </div>
      {otherDefaults.length > 0 && (
        <div className='text-body text-ink-4 -mt-2'>
          Project defaults stay where they are ({otherDefaults.join('; ')}). Choose “Make default” on
          a model here to move one to this connection.
        </div>
      )}

      <div className='flex flex-col gap-3'>
        <SectionEyebrow>Limits for every request</SectionEyebrow>
        <div className='grid grid-cols-1 gap-3.5 @lg:grid-cols-3'>
          <Field label='Max reply length' htmlFor='lm-max-tokens'>
            <TextInput
              id='lm-max-tokens'
              inputMode='numeric'
              value={limits.maxOutputTokens == null ? '' : formatInt(limits.maxOutputTokens)}
              placeholder='—'
              onChange={(e) =>
                onLimitsChange({
                  ...limits,
                  maxOutputTokens: Number(e.target.value.replace(/\D/g, '')) || 0
                })
              }
              suffix='tokens'
            />
          </Field>
          <Field label='Timeout' htmlFor='lm-timeout'>
            <TextInput
              id='lm-timeout'
              inputMode='numeric'
              value={limits.timeoutSeconds == null ? '' : String(limits.timeoutSeconds)}
              placeholder='—'
              onChange={(e) =>
                onLimitsChange({
                  ...limits,
                  timeoutSeconds: Number(e.target.value.replace(/\D/g, '')) || 0
                })
              }
              suffix='seconds'
            />
          </Field>
          <Field label='Retries on error' htmlFor='lm-retries'>
            <SelectBox
              id='lm-retries'
              value={String(limits.retries ?? 0)}
              onChange={(v) => onLimitsChange({ ...limits, retries: Number(v) })}
              options={[0, 1, 2, 3, 4, 5].map((n) => ({
                value: String(n),
                label: String(n)
              }))}
            />
          </Field>
        </div>
        <PromptCacheControl provider={provider} limits={limits} onLimitsChange={onLimitsChange} />
        <Field label={`If ${name} is down, fall back to`} htmlFor='lm-fallback'>
          <SelectBox
            id='lm-fallback'
            value={fallbackId ?? NO_FALLBACK}
            onChange={(v) => onFallbackChange(v === NO_FALLBACK ? null : v)}
            options={fallbacks}
          />
        </Field>
      </div>
    </>
  );
}

/**
 * Prompt caching (opt-in, off by default): a switch plus, where the provider has one, the cache
 * lifetime. Hidden for providers that don't offer it.
 */
export function PromptCacheControl({
  provider,
  limits,
  onLimitsChange
}: {
  provider: string;
  limits: ModelLimits;
  onLimitsChange: (next: ModelLimits) => void;
}) {
  const support = promptCacheSupport(provider);
  if (!support) return null;
  const on = !!limits.promptCache?.enabled;
  const ttl = limits.promptCache?.ttl ?? '5m';
  const set = (enabled: boolean, nextTtl: '5m' | '1h') =>
    onLimitsChange({ ...limits, promptCache: enabled ? { enabled: true, ttl: nextTtl } : null });
  return (
    <div className='border-border flex flex-col gap-3 rounded-tile border p-3.5'>
      <div className='flex items-start justify-between gap-3'>
        <div className='flex min-w-0 flex-col gap-1'>
          <span className='text-meta font-medium'>Prompt caching</span>
          <span className='text-ink-4 text-xs'>
            {support === 'automatic'
              ? 'The provider caches repeated prompt prefixes on its own. Turning this on keeps the system prompt first on every turn so the prefix stays stable.'
              : 'Marks the stable part of each request (instructions, tools, conversation so far) as cacheable. Repeated turns read it back at a lower price and latency. Writing to the cache costs a little more than a normal request.'}
          </span>
        </div>
        <Toggle checked={on} onChange={(v) => set(v, ttl)} label='Prompt caching' />
      </div>
      {on && support === 'breakpoints' && (
        <Field
          label='Keep cached for'
          help={
            provider === 'BEDROCK'
              ? 'Each cache read restarts the timer. On Bedrock only Claude and Nova models cache, and 1 hour applies to Claude only. 1 hour costs more to write.'
              : 'Each cache read restarts the timer. 1 hour costs more to write; pick it when turns are often more than 5 minutes apart.'
          }
        >
          <Segmented<'5m' | '1h'>
            value={ttl}
            onChange={(v) => set(true, v)}
            options={[
              { value: '5m', label: '5 minutes' },
              { value: '1h', label: '1 hour' }
            ]}
          />
        </Field>
      )}
    </div>
  );
}

function RoleCell({
  on,
  role,
  chat,
  onMakeDefault
}: {
  on: boolean;
  role: ModelSelection['role'];
  chat: boolean;
  onMakeDefault: () => void;
}) {
  // Below @md the column is 40px: a star (filled tone = the default; outline button = make default).
  if (!on)
    return (
      <span className='text-ink-6'>
        <span className='@md:hidden' aria-label='Off'>
          –
        </span>
        <span className='hidden @md:inline'>Off</span>
      </span>
    );
  if (role === 'DEFAULT_CHAT' || role === 'DEFAULT_EMBEDDING') {
    const label = role === 'DEFAULT_CHAT' ? 'Default chat' : 'Default embedding';
    const tone = role === 'DEFAULT_CHAT' ? 'bg-primary-soft text-primary-text' : 'bg-brand-soft text-brand-text';
    return (
      <>
        <span title={label} aria-label={label} className={cn('flex size-6 items-center justify-center rounded-tag @md:hidden', tone)}>
          <Icon name='star' size={15} fill='currentColor' />
        </span>
        <span className={cn('text-label hidden rounded-tag px-2 py-0.5 whitespace-nowrap @md:inline', tone)}>{label}</span>
      </>
    );
  }
  const hint = chat ? 'Make this the default chat model' : 'Make this the default embedding model';
  return (
    <button
      type='button'
      onClick={onMakeDefault}
      title={hint}
      aria-label={hint}
      className='text-ink-5 hover:text-primary group flex items-center text-left transition-colors max-@md:size-6 max-@md:justify-center'
    >
      <Icon name='star' size={15} className='opacity-50 group-hover:opacity-100 @md:hidden' />
      <span className='hidden @md:inline @md:group-hover:hidden'>Available</span>
      <span className='hidden whitespace-nowrap @md:group-hover:inline'>Make default</span>
    </button>
  );
}
