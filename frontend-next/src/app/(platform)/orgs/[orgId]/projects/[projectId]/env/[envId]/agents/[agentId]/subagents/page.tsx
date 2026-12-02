import PageContainer from '@/components/layout/page-container';
import { SubagentsView } from '@/features/platform/agents/subagents/components/subagents-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Subagents' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string; agentId: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId, agentId } = await params;

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <SubagentsView orgId={orgId} projectId={projectId} envId={envId} agentId={agentId} />
      </React.Suspense>
    </PageContainer>
  );
}
