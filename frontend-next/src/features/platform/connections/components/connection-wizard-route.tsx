'use client';

/**
 * Route glue for the full-page connection wizards: picks the wizard by type, and in manage mode
 * (`models/connections/[connectionId]`) resolves the connection's type/provider from the list
 * endpoint first.
 */

import { Icon } from '@/components/icons';
import { useQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { connectionsQueryOptions } from '../api/queries';
import { TYPE_FROM_SLUG, type ConnectionType, type ConnectionTypeSlug } from '../types';
import { LanguageModelWizard } from './language-model-wizard';
import { RerankerWizard } from './reranker-wizard';
import { VectorDbWizard } from './vector-db-wizard';

function Wizard({
  type,
  ...props
}: {
  type: ConnectionType;
  orgId: string;
  projectId: string;
  provider: string;
  connectionId?: string;
  backHref: string;
}) {
  if (type === 'LANGUAGE_MODEL') return <LanguageModelWizard key={props.connectionId ?? props.provider} {...props} />;
  if (type === 'RERANKER') return <RerankerWizard key={props.connectionId ?? props.provider} {...props} />;
  return <VectorDbWizard key={props.connectionId ?? props.provider} {...props} />;
}

function NotFound({ backHref, message }: { backHref: string; message: string }) {
  return (
    <div className='flex flex-col items-start gap-3 px-10 py-10'>
      <div className='text-body text-ink-3 flex items-center gap-2'>
        <Icon name='error' size={18} className='text-danger' />
        {message}
      </div>
      <Link href={backHref} className='text-body text-primary font-medium'>
        Back to Models &amp; data
      </Link>
    </div>
  );
}

export function ConnectionWizardRoute({
  orgId,
  projectId,
  typeSlug,
  provider
}: {
  orgId: string;
  projectId: string;
  typeSlug: string;
  provider: string;
}) {
  const backHref = `/orgs/${orgId}/projects/${projectId}/models`;
  const type = TYPE_FROM_SLUG[typeSlug as ConnectionTypeSlug];
  if (!type) return <NotFound backHref={backHref} message={`Unknown connection type “${typeSlug}”.`} />;
  return <Wizard type={type} orgId={orgId} projectId={projectId} provider={provider} backHref={backHref} />;
}

export function ManageConnectionRoute({ orgId, projectId, connectionId }: { orgId: string; projectId: string; connectionId: string }) {
  const backHref = `/orgs/${orgId}/projects/${projectId}/models`;
  const { data, isLoading, error } = useQuery(connectionsQueryOptions(projectId));
  if (isLoading) return <div className='text-body text-ink-4 px-10 py-10'>Loading connection…</div>;
  if (error) return <NotFound backHref={backHref} message='Couldn’t load this connection.' />;
  const conn = data?.find((c) => c.id === connectionId);
  if (!conn) return <NotFound backHref={backHref} message='This connection doesn’t exist (any more).' />;
  return (
    <Wizard
      type={conn.type}
      orgId={orgId}
      projectId={projectId}
      provider={conn.provider}
      connectionId={conn.id}
      backHref={backHref}
    />
  );
}
