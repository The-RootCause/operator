import PageContainer from '@/components/layout/page-container';
import { ObservabilityDestinationsView } from '@/features/platform/observability/components/observability-destinations-view';
import { PageHeader } from '@/features/platform/settings/components/page-header';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Observability' };

type PageProps = { params: Promise<{ orgId: string; projectId: string }> };

/**
 * Project → Observability: OTLP trace destinations as a catalog (Connected list + one card per
 * preset). Cards and rows open the full-page wizard at `observability/connect/[preset]` /
 * `observability/[destinationId]`.
 */
export default async function Page({ params }: PageProps) {
  const { orgId, projectId } = await params;
  return (
    <PageContainer>
      <PageHeader
        className='mb-5'
        title='Observability'
        description="Export this project's agent traces (LLM calls, tool runs, retrieval) over OpenTelemetry. Every destination is tested with a real span before it's saved."
      />
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <ObservabilityDestinationsView orgId={orgId} projectId={projectId} />
      </React.Suspense>
    </PageContainer>
  );
}
