'use client';

/**
 * Route glue for the full-page observability destination wizard: resolves the preset from
 * `GET /observability/presets` (new: `observability/connect/[preset]`), or the saved
 * destination and then its preset (manage: `observability/[destinationId]`).
 */

import { Icon } from '@/components/icons';
import { useQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { observabilityDestinationQueryOptions, observabilityPresetsQueryOptions } from '../api/queries';
import { DestinationWizard } from './destination-wizard';

function Message({ backHref, message, loading }: { backHref: string; message: string; loading?: boolean }) {
  if (loading) return <div className='text-body text-ink-4 px-10 py-10'>{message}</div>;
  return (
    <div className='flex flex-col items-start gap-3 px-10 py-10'>
      <div className='text-body text-ink-3 flex items-center gap-2'>
        <Icon name='error' size={18} className='text-danger' />
        {message}
      </div>
      <Link href={backHref} className='text-body text-primary font-medium'>
        Back to Observability
      </Link>
    </div>
  );
}

const backHrefOf = (orgId: string, projectId: string) => `/orgs/${orgId}/projects/${projectId}/observability`;

export function ObservabilityConnectRoute({ orgId, projectId, presetId }: { orgId: string; projectId: string; presetId: string }) {
  const backHref = backHrefOf(orgId, projectId);
  const presetsQ = useQuery(observabilityPresetsQueryOptions());
  if (presetsQ.isLoading) return <Message backHref={backHref} message='Loading…' loading />;
  if (presetsQ.error) return <Message backHref={backHref} message='Couldn’t load the destination presets.' />;
  const preset = presetsQ.data?.find((p) => p.id === presetId.toLowerCase());
  if (!preset) return <Message backHref={backHref} message={`Unknown observability destination “${presetId}”.`} />;
  return <DestinationWizard key={preset.id} projectId={projectId} preset={preset} backHref={backHref} />;
}

export function ObservabilityManageRoute({ orgId, projectId, destinationId }: { orgId: string; projectId: string; destinationId: string }) {
  const backHref = backHrefOf(orgId, projectId);
  const presetsQ = useQuery(observabilityPresetsQueryOptions());
  const detailQ = useQuery(observabilityDestinationQueryOptions(projectId, destinationId));
  if (presetsQ.isLoading || detailQ.isLoading) return <Message backHref={backHref} message='Loading destination…' loading />;
  if (detailQ.error) return <Message backHref={backHref} message='This destination doesn’t exist (any more).' />;
  if (presetsQ.error) return <Message backHref={backHref} message='Couldn’t load the destination presets.' />;
  const preset = presetsQ.data?.find((p) => p.id === detailQ.data?.preset) ?? presetsQ.data?.find((p) => p.id === 'otlp');
  if (!preset || !detailQ.data) return <Message backHref={backHref} message='This destination’s provider is unknown.' />;
  return <DestinationWizard key={destinationId} projectId={projectId} preset={preset} destinationId={destinationId} backHref={backHref} />;
}
