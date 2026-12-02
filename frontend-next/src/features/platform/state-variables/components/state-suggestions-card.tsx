'use client';

import * as React from 'react';
import { useSuspenseQuery } from '@tanstack/react-query';
import { Button, Dropdown, Tooltip } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { Callout, Mono, Pill, SectionCard } from '@/components/platform/ds';
import { RoleGate } from '@/components/platform/role-gate';
import { QueryBoundary } from '@/components/platform/states';
import { getErrorMessage, mutationErrorMessage } from '@/lib/platform-api/errors';
import { cn, formatExactTime, formatRelativeTime } from '@/lib/utils';
import type { StateShapeSuggestion } from '@/types/platform';
import { useDeclareStateSuggestion, useDismissStateSuggestion } from '../api/mutations';
import { stateSuggestionsQueryOptions } from '../api/queries';
import {
  flattenShape,
  formatExample,
  formatInferredType,
  formatPct,
  formatPresence,
  formatSource,
  mismatchMessage,
  needsTypeChoice,
  splitSuggestions,
  typeChoices
} from '../lib/suggestions';

/**
 * "Detected from initializations" — keys observed repeatedly in conversations' initial state that
 * aren't declared yet, plus warnings for declared keys whose observed type disagrees. Rendered under
 * the declared table in the Variables page's Conversation state tab. Self-contained boundary: while
 * loading, and on any error (a 404 from a backend without the endpoint included), it renders
 * nothing, so it can never break the page.
 */
export function StateSuggestionsCard({ envId }: { envId: string }) {
  return (
    <QueryBoundary fallback={null} renderError={() => null} resetKeys={[envId]}>
      <StateSuggestionsCardInner envId={envId} />
    </QueryBoundary>
  );
}

function StateSuggestionsCardInner({ envId }: { envId: string }) {
  const { data } = useSuspenseQuery(stateSuggestionsQueryOptions(envId));
  const { suggestions, mismatches } = React.useMemo(() => splitSuggestions(data), [data]);

  return (
    <SectionCard
      title={
        <span className='inline-flex items-center gap-2'>
          <Icons.sparkles size={16} className='text-primary' />
          Detected from initializations
          {suggestions.length > 0 && (
            <Pill tone='primary' className='h-[18px] px-1.5'>
              {suggestions.length}
            </Pill>
          )}
        </span>
      }
      description='Undeclared keys are suggested once they show up repeatedly in initial state — start endpoints, runtime interact state.variables, the transcript state API and state PATCHes.'
      flush
    >
      {mismatches.length > 0 && (
        <div className='border-border flex flex-col gap-2 border-b px-5 py-3'>
          {mismatches.map((m) => (
            <MismatchCallout key={m.key} suggestion={m} />
          ))}
        </div>
      )}
      {suggestions.length === 0 ? (
        <div className='text-ink-4 px-5 py-3.5 text-body'>No undeclared keys detected yet.</div>
      ) : (
        suggestions.map((s) => <SuggestionRow key={s.key} envId={envId} suggestion={s} />)
      )}
    </SectionCard>
  );
}

function MismatchCallout({ suggestion: s }: { suggestion: StateShapeSuggestion }) {
  return (
    <Callout tone='warning' icon={<Icons.warning size={16} />} className='py-2.5'>
      <span title={mismatchMessage(s)}>
        <Mono className='font-medium'>{s.key}</Mono> is declared <Mono>{s.declaredType ?? '—'}</Mono> but
        initializations sent <Mono>{formatInferredType(s.inferredType)}</Mono>
        <span className='opacity-80'>
          {' '}
          · seen {s.occurrences} {s.occurrences === 1 ? 'time' : 'times'}
        </span>
      </span>
    </Callout>
  );
}

function SuggestionRow({ envId, suggestion: s }: { envId: string; suggestion: StateShapeSuggestion }) {
  const [shapeOpen, setShapeOpen] = React.useState(false);
  const declare = useDeclareStateSuggestion(envId);
  const dismiss = useDismissStateSuggestion(envId);
  const shapeRows = React.useMemo(() => flattenShape(s.key, s.shape), [s.key, s.shape]);

  function handleDeclare(type?: string) {
    declare.mutate(
      { key: s.key, input: type ? { type } : {} },
      {
        onSuccess: (created) => toast.success(`Declared "${s.key}" as ${created?.type ?? type ?? s.suggestedType}`),
        onError: (err) =>
          toast.error(mutationErrorMessage(err, getErrorMessage(err, `Couldn't declare "${s.key}". Try again.`)))
      }
    );
  }

  function handleDismiss() {
    dismiss.mutate(s.key, {
      onSuccess: () => toast.success(`Dismissed "${s.key}"`),
      onError: (err) => toast.error(mutationErrorMessage(err, `Couldn't dismiss "${s.key}". Try again.`))
    });
  }

  const busy = declare.isPending || dismiss.isPending;

  return (
    <div className='border-border border-b px-5 py-3.5 last:border-b-0'>
      <div className='flex items-start justify-between gap-4'>
        <div className='flex min-w-0 flex-col gap-1.5'>
          <div className='flex flex-wrap items-center gap-2'>
            <span className='text-ink font-mono text-body font-medium'>{s.key}</span>
            <Pill tone={s.inconsistent ? 'warning' : 'primary'} mono>
              {formatInferredType(s.inferredType)}
            </Pill>
            {s.inconsistent && (
              <Tooltip title='Seen with more than one type — pick the type to declare.'>
                <Pill tone='warning' shape='badge' icon={<Icons.warning size={13} />}>
                  inconsistent
                </Pill>
              </Tooltip>
            )}
            {s.redacted && (
              <Tooltip title='Looks like a secret (token, key, password, auth, email) — no example values are kept.'>
                <Pill tone='neutral' shape='badge' icon={<Icons.lock size={13} />}>
                  redacted
                </Pill>
              </Tooltip>
            )}
          </div>
          <div className='text-ink-4 flex flex-wrap items-center gap-x-1.5 text-xs'>
            <span>
              seen {s.occurrences} {s.occurrences === 1 ? 'time' : 'times'}
            </span>
            <span aria-hidden>·</span>
            <span>in {formatPresence(s.presenceRatio)} of initializations</span>
            {s.sources.length > 0 && (
              <>
                <span aria-hidden>·</span>
                <span>via {s.sources.map(formatSource).join(', ')}</span>
              </>
            )}
            {s.lastSeen && (
              <>
                <span aria-hidden>·</span>
                <span title={formatExactTime(s.lastSeen)}>last {formatRelativeTime(s.lastSeen)}</span>
              </>
            )}
          </div>
          {!s.redacted && s.examples.length > 0 && (
            <div className='flex min-w-0 flex-wrap items-center gap-1.5'>
              <span className='text-ink-5 text-xs'>e.g.</span>
              {s.examples.slice(0, 3).map((ex, i) => (
                <Mono key={i} chip className='max-w-[260px] truncate' title={formatExample(ex, 500)}>
                  {formatExample(ex)}
                </Mono>
              ))}
            </div>
          )}
          {shapeRows.length > 0 && (
            <button
              type='button'
              onClick={() => setShapeOpen((o) => !o)}
              aria-expanded={shapeOpen}
              className='text-primary hover:text-primary-hover inline-flex items-center gap-0.5 self-start text-xs font-medium'
            >
              <Icons.chevronRight size={14} className={cn('transition-transform', shapeOpen && 'rotate-90')} />
              {shapeOpen ? 'Hide shape' : `Show shape · ${shapeRows.length} ${shapeRows.length === 1 ? 'path' : 'paths'}`}
            </button>
          )}
        </div>
        <div className='flex shrink-0 items-center gap-2'>
          <RoleGate>
            <Button size='small' type='text' onClick={handleDismiss} loading={dismiss.isPending} disabled={busy}>
              Dismiss
            </Button>
          </RoleGate>
          <RoleGate>
            {needsTypeChoice(s) ? (
              <DeclareAsButton
                inferredType={s.inferredType}
                loading={declare.isPending}
                disabled={busy}
                onPick={handleDeclare}
              />
            ) : (
              <Button size='small' onClick={() => handleDeclare()} loading={declare.isPending} disabled={busy}>
                Declare as {s.suggestedType}
              </Button>
            )}
          </RoleGate>
        </div>
      </div>
      {shapeOpen && shapeRows.length > 0 && (
        <div className='border-border bg-surface-subtle mt-2.5 overflow-hidden rounded-input border'>
          {shapeRows.map((r) => (
            <div
              key={r.path}
              className='border-border grid grid-cols-[minmax(0,1fr)_120px_64px] items-center gap-3 border-b px-3 py-1.5 text-xs last:border-b-0'
            >
              <Mono className='text-ink-2 truncate' title={r.path}>
                <span style={{ paddingLeft: `${(r.depth - 1) * 12}px` }}>{r.path}</span>
              </Mono>
              <Mono className='text-ink-3'>{formatInferredType(r.type)}</Mono>
              <span className='text-ink-4 text-right font-mono' title={`${r.seen} sampled`}>
                {r.presencePct == null ? `${r.seen}×` : formatPct(r.presencePct)}
              </span>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

/** Declare for an ambiguous key: a small menu of types, the inferred ones first. */
function DeclareAsButton({
  inferredType,
  loading,
  disabled,
  onPick
}: {
  inferredType: string;
  loading?: boolean;
  disabled?: boolean;
  onPick: (type: string) => void;
}) {
  return (
    <Dropdown
      trigger={['click']}
      disabled={disabled}
      menu={{
        items: typeChoices(inferredType).map((t) => ({ key: t, label: t })),
        onClick: ({ key }) => onPick(key)
      }}
    >
      <Button size='small' loading={loading} disabled={disabled}>
        <span className='inline-flex items-center gap-1'>
          Declare as… <Icons.chevronDown size={14} />
        </span>
      </Button>
    </Dropdown>
  );
}
