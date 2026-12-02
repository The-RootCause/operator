'use client';

/**
 * Project → Observability (its own page + sidebar entry), laid out like Models & data: a "Connected"
 * list of the project's OTLP trace destinations (last test passed/failed, enabled, capture content)
 * with quick actions (enable/disable, send test span, delete), then one provider card per preset
 * from `GET /api/v1/observability/presets`. A card opens the full-page wizard
 * (`observability/connect/[preset]`); a row opens it in manage mode
 * (`observability/[destinationId]`). MEMBER reads, ADMIN writes (`RoleGate`).
 */

import { AlertModal } from '@/components/modal/alert-modal';
import { Icon } from '@/components/icons';
import { ProviderTile } from '@/components/icons/provider-tile';
import { Toggle } from '@/components/platform/connection-wizard/primitives';
import { RoleGate } from '@/components/platform/role-gate';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { cn, formatExactTime } from '@/lib/utils';
import { useQuery, useSuspenseQuery } from '@tanstack/react-query';
import Link from 'next/link';
import * as React from 'react';
import { toast } from 'sonner';
import { useDeleteObservabilityDestination, useTestObservabilityDestination, useUpdateObservabilityDestination } from '../api/mutations';
import { observabilityDestinationsQueryOptions, observabilityPresetsQueryOptions } from '../api/queries';
import type { ObservabilityDestination, ObservabilityPreset } from '../api/types';
import { friendlyResult } from './destination-wizard/state';

/** Card taglines when the backend's preset view has none. */
const TAGLINES: Record<string, string> = {
  braintrust: 'Evals and production logs',
  phoenix: 'Open source, self-hostable',
  arize: 'LLM tracing and evals',
  langfuse: 'Open-source LLM tracing',
  honeycomb: 'High-cardinality tracing',
  datadog: 'LLM Observability or APM',
  otlp: 'Any OpenTelemetry collector'
};

function timeAgo(iso: string) {
  const s = Math.max(0, (Date.now() - new Date(iso).getTime()) / 1000);
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.floor(s / 60)}m ago`;
  if (s < 86400) return `${Math.floor(s / 3600)}h ago`;
  return `${Math.floor(s / 86400)}d ago`;
}

function hostOf(endpoint: string) {
  try {
    return new URL(endpoint).host;
  } catch {
    return endpoint;
  }
}

export function ObservabilityDestinationsView({ orgId, projectId }: { orgId: string; projectId: string }) {
  const { data: destinations } = useSuspenseQuery(observabilityDestinationsQueryOptions(projectId));
  const { data: presets = [], error: presetsError } = useQuery(observabilityPresetsQueryOptions());
  const [deleteTarget, setDeleteTarget] = React.useState<ObservabilityDestination | null>(null);
  const remove = useDeleteObservabilityDestination(projectId);
  const base = `/orgs/${orgId}/projects/${projectId}/observability`;
  const presetOf = (id: string) => presets.find((p) => p.id === id);

  return (
    <div className='flex flex-col gap-5'>
      <section className='flex flex-col gap-2.5'>
        <h2 className='text-title font-semibold'>Connected</h2>
        <div className='bg-card border-border overflow-x-auto rounded-card border'>
          <ConnectedTable
            orgId={orgId}
            projectId={projectId}
            rows={destinations}
            base={base}
            presetOf={presetOf}
            onDelete={setDeleteTarget}
          />
        </div>
      </section>

      <section className='flex flex-col gap-2.5'>
        <div className='flex flex-wrap items-baseline gap-x-2.5 gap-y-0.5'>
          <h2 className='text-title font-semibold'>Trace destinations</h2>
          <span className='text-meta text-ink-4'>OTLP with OpenInference attributes</span>
        </div>
        {presetsError ? (
          <div className='text-body text-danger flex items-center gap-2.5'>
            <Icon name='error' size={18} />
            Couldn&apos;t load the destination presets.
          </div>
        ) : (
          <div className='grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4'>
            {presets.map((p) => (
              <PresetCard key={p.id} preset={p} base={base} connected={destinations.filter((d) => d.preset === p.id)} />
            ))}
          </div>
        )}
      </section>

      <AlertModal
        isOpen={deleteTarget !== null}
        onClose={() => setDeleteTarget(null)}
        onConfirm={() =>
          deleteTarget &&
          remove.mutate(deleteTarget.id, {
            onSuccess: () => {
              toast.success('Destination deleted');
              setDeleteTarget(null);
            },
            onError: (e) => toast.error(getErrorMessage(e, "Couldn't delete the destination."))
          })
        }
        loading={remove.isPending}
        title='Delete trace destination?'
        description='Traces stop being exported to it right away, and its stored credentials are discarded. Traces already sent stay with the provider.'
        confirmLabel='Delete'
      />
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------
 * Connected table (same grid language as Models & data's)
 * ------------------------------------------------------------------------------------------- */

// ≥ md: the Models & data grid. Below md each row is its own wrapped card (row wrapper is
// `md:contents`), so the quick actions never scroll off a phone screen.
const GRID =
  'flex flex-col md:grid md:min-w-[760px] md:grid-cols-[minmax(0,3fr)_minmax(0,2fr)_minmax(0,1.6fr)_96px_minmax(0,2.2fr)] md:items-center';
const TH = 'bg-surface-subtle text-ink-5 text-caption tracking-eyebrow hidden self-stretch px-3 py-2.5 font-medium uppercase md:block';
const ROW = 'border-surface-sunken flex flex-wrap items-center gap-x-4 gap-y-2.5 px-4 py-3.5 [&+&]:border-t md:contents';
const TD = 'flex items-center md:border-surface-sunken md:min-h-[58px] md:self-stretch md:border-t md:px-3';

function ConnectedTable({
  orgId,
  projectId,
  rows,
  base,
  presetOf,
  onDelete
}: {
  orgId: string;
  projectId: string;
  rows: ObservabilityDestination[];
  base: string;
  presetOf: (id: string) => ObservabilityPreset | undefined;
  onDelete: (d: ObservabilityDestination) => void;
}) {
  const update = useUpdateObservabilityDestination(projectId);
  const test = useTestObservabilityDestination(projectId);

  const toggleEnabled = (d: ObservabilityDestination) =>
    update.mutate(
      { id: d.id, input: { enabled: !d.enabled } },
      {
        onSuccess: () => toast.success(d.enabled ? `${d.name} disabled` : `${d.name} enabled`),
        onError: (e) => toast.error(getErrorMessage(e, "Couldn't update the destination."))
      }
    );

  const runTest = (d: ObservabilityDestination) =>
    test.mutate(d.id, {
      onSuccess: (r) => {
        const f = friendlyResult(r, presetOf(d.preset)?.label ?? d.preset);
        if (r.ok) toast.success(`Test span accepted (${r.latencyMs} ms)`);
        else toast.error(f.title, { description: f.hint });
      },
      onError: (e) => toast.error(getErrorMessage(e, "Couldn't send the test span."))
    });

  // Empty: a plain line, outside the min-width grid (so it never scrolls sideways on a phone).
  if (rows.length === 0)
    return (
      <div className='text-body text-ink-4 flex items-center gap-2.5 px-[18px] py-4'>
        <Icon name='monitoring' size={18} className='text-ink-5 shrink-0' />
        No trace destination yet. Pick a provider below. Each one is tested with a real span before it&apos;s saved.
      </div>
    );
  return (
    <div className={GRID}>
      <div className={cn(TH, 'px-[18px]')}>Destination</div>
      <div className={TH}>Last test</div>
      <div className={TH}>Content</div>
      <div className={TH}>Enabled</div>
      <div className={TH} />
      {rows.map((d) => {
        const href = `${base}/${d.id}`;
        const last = d.lastTest ?? null;
        const failed = last?.status === 'FAILED';
        const envCount = d.environmentIds?.length ?? 0;
        const testing = test.isPending && test.variables === d.id;
        return (
          <div key={d.id} className={ROW}>
            <Link
              href={href}
              className={cn(TD, 'text-ink w-full gap-3 hover:[&_.dest-name]:underline md:w-auto md:px-[18px]', !d.enabled && 'opacity-70')}
            >
              <ProviderTile provider={d.preset.toUpperCase()} size={32} />
              <span className='flex min-w-0 flex-col gap-0.5'>
                <span className='dest-name text-body truncate font-medium'>{d.name}</span>
                <span className='text-label text-ink-4 truncate font-mono' title={d.endpoint}>
                  {hostOf(d.endpoint)}
                  {envCount > 0 ? ` · ${envCount} env${envCount === 1 ? '' : 's'}` : ''}
                </span>
              </span>
            </Link>
            <div className={cn(TD, 'text-body gap-1.5', failed ? 'text-danger' : 'text-success-text')} title={last?.message ?? undefined}>
              {last ? (
                <>
                  <span className={cn('size-[7px] shrink-0 rounded-full', failed ? 'bg-danger' : 'bg-success')} />
                  <span className='truncate' title={formatExactTime(last.at)}>
                    {failed ? `Failed${last.httpStatus ? ` · HTTP ${last.httpStatus}` : ''}` : `Passed · ${timeAgo(last.at)}`}
                  </span>
                </>
              ) : (
                <span className='text-ink-5'>Not tested</span>
              )}
            </div>
            <div className={TD}>
              <span
                title={d.captureContent ? 'Prompts, replies and tool I/O are included in exported spans.' : 'Metadata only: no message or document text.'}
                className={cn(
                  'text-label rounded-tag px-[7px] py-0.5 whitespace-nowrap',
                  d.captureContent ? 'bg-warning-soft text-warning-text' : 'bg-segmented-track text-ink-2'
                )}
              >
                {d.captureContent ? 'Content on' : 'Metadata only'}
              </span>
            </div>
            <div className={TD}>
              <RoleGate orgId={orgId}>
                <Toggle
                  checked={d.enabled}
                  disabled={update.isPending && update.variables?.id === d.id}
                  onChange={() => toggleEnabled(d)}
                  label={d.enabled ? `Disable ${d.name}` : `Enable ${d.name}`}
                />
              </RoleGate>
            </div>
            <div className={cn(TD, 'ml-auto justify-end gap-1 md:ml-0')}>
              <RoleGate orgId={orgId}>
                <button
                  type='button'
                  onClick={() => runTest(d)}
                  disabled={testing}
                  className='text-body text-ink-2 hover:bg-hover-wash flex h-8 items-center gap-1.5 rounded-button px-2.5 font-medium whitespace-nowrap transition-colors disabled:opacity-50'
                >
                  <Icon name={testing ? 'progress_activity' : 'science'} size={16} className={cn(testing && 'animate-spin')} />
                  Test
                </button>
              </RoleGate>
              <Link href={href} className='text-body text-primary hover:text-primary-hover px-2.5 font-medium'>
                {failed ? 'Fix' : 'Manage'}
              </Link>
              <RoleGate orgId={orgId} mode='hide'>
                <button
                  type='button'
                  aria-label={`Delete ${d.name}`}
                  onClick={() => onDelete(d)}
                  className='text-ink-4 hover:text-danger hover:bg-danger-soft flex size-8 items-center justify-center rounded-button transition-colors'
                >
                  <Icon name='delete' size={17} />
                </button>
              </RoleGate>
            </div>
          </div>
        );
      })}
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------
 * Provider card
 * ------------------------------------------------------------------------------------------- */

function PresetCard({ preset, base, connected }: { preset: ObservabilityPreset; base: string; connected: ObservabilityDestination[] }) {
  const connectHref = `${base}/connect/${preset.id}`;
  const first = connected[0];
  const href = first ? `${base}/${first.id}` : connectHref;
  const card = (
    <Link
      href={href}
      className='bg-card border-border text-ink hover:border-primary hover:ring-focus-ring focus-visible:border-primary focus-visible:ring-focus-ring flex h-[60px] items-center gap-3 rounded-tile border px-3.5 py-3 outline-none transition-[border-color,box-shadow] hover:ring-3 focus-visible:ring-3'
    >
      <ProviderTile provider={preset.id.toUpperCase()} size={32} />
      <span className='flex min-w-0 flex-1 flex-col gap-0.5'>
        <span className='text-body-lg truncate font-medium'>{preset.label}</span>
        <span className='text-ink-4 truncate text-xs'>{preset.tagline || TAGLINES[preset.id] || 'OTLP traces'}</span>
      </span>
      {first && (
        <span className='bg-success-soft text-success-text text-caption shrink-0 rounded-tag px-[7px] py-0.5 whitespace-nowrap'>
          Connected
        </span>
      )}
    </Link>
  );
  if (!first) return card;
  // Already connected: the card opens it, so a second destination for the same vendor needs its own way in.
  return (
    <div className='flex flex-col gap-1'>
      {card}
      <Link
        href={connectHref}
        className='text-meta text-primary hover:text-primary-hover flex w-fit items-center gap-1 px-1 font-medium'
        aria-label={`Add another ${preset.label} destination`}
      >
        <Icon name='add' size={14} />
        Add another
      </Link>
    </div>
  );
}
