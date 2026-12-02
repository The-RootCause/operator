import PageContainer from '@/components/layout/page-container';
import { PageHeader } from '@/features/platform/settings/components/page-header';
import { ModelConfigsView } from '@/features/platform/model-configs/components/model-configs-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Model configs' };

type PageProps = { params: Promise<{ orgId: string; projectId: string }> };

/**
 * The pre-connections model-configs table, kept reachable from Models & data ("All model configs")
 * so configs that aren't attached to a connection (created via the old page) are never stranded.
 * Each row still opens the old editor at `models/[modelConfigId]`.
 */
export default async function Page({ params }: PageProps) {
  const { orgId, projectId } = await params;
  return (
    <PageContainer>
      <PageHeader
        className='mb-5'
        title='Model configs'
        description='Every model config in this project, including ones not attached to a connection yet.'
      />
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <ModelConfigsView orgId={orgId} projectId={projectId} />
      </React.Suspense>
    </PageContainer>
  );
}
