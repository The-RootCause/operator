import PageContainer from '@/components/layout/page-container';
import { SubagentDetailView } from '@/features/platform/agents/subagents/components/subagent-detail-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Subagent' };

type PageProps = {
  params: Promise<{ orgId: string; projectId: string; envId: string; agentId: string; childAgentId: string }>;
};

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId, agentId, childAgentId } = await params;

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 8 }} />}>
        <SubagentDetailView orgId={orgId} projectId={projectId} envId={envId} agentId={agentId} childAgentId={childAgentId} />
      </React.Suspense>
    </PageContainer>
  );
}
