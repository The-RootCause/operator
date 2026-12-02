import PageContainer from '@/components/layout/page-container';
import { AgentEditorView } from '@/features/platform/agents/components/agent-editor-view';
import { Skeleton } from 'antd';
import { ensureFound } from '@/lib/platform-api/server-guards';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Agent Editor' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string; agentId: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId, agentId } = await params;
  // Unknown id → in-shell not-found state, not a client crash.
  // 'new' is the create route, not an id: skip the existence check.
  if (agentId !== 'new') await ensureFound(`/environments/${encodeURIComponent(envId)}/agents/${encodeURIComponent(agentId)}`);

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 6 }} />}>
        <AgentEditorView orgId={orgId} projectId={projectId} envId={envId} agentId={agentId} />
      </React.Suspense>
    </PageContainer>
  );
}
