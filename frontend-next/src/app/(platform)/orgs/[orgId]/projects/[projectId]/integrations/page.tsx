import PageContainer from '@/components/layout/page-container';
import { Icon } from '@/components/icons';
import { HandoffIntegrationsView } from '@/features/platform/handoff/components/handoff-integrations-view';
import { RuntimeApiKeysView } from '@/features/platform/runtime-api-keys/components/runtime-api-keys-view';
import { PageHeader } from '@/features/platform/settings/components/page-header';
import { Skeleton } from 'antd';
import Link from 'next/link';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Integrations' };

type PageProps = { params: Promise<{ orgId: string; projectId: string }> };

/** Project-level integrations: runtime API keys (inbound calls to the runtime API) and the Voiceflow-compatible custom human handoff service. Trace export has its own Observability page. */
export default async function Page({ params }: PageProps) {
  const { orgId, projectId } = await params;
  return (
    <PageContainer>
      <PageHeader className='mb-5' title='Integrations' description='Keys your apps use to call this project, and services it hands conversations to.' />
      <div className='mb-8'>
        <RuntimeApiKeysView orgId={orgId} projectId={projectId} />
      </div>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <HandoffIntegrationsView orgId={orgId} projectId={projectId} />
      </React.Suspense>
      <Link
        href={`/orgs/${orgId}/projects/${projectId}/observability`}
        className='text-meta text-ink-4 hover:text-ink mt-6 flex w-fit items-center gap-1.5 transition-colors'
      >
        <Icon name='monitoring' size={16} />
        Trace export moved to Observability →
      </Link>
    </PageContainer>
  );
}
