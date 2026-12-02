import PageContainer from '@/components/layout/page-container';
import { AgentsListView } from '@/features/platform/agents/components/agents-list-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Agents' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

// The page header (title + Table/Flow toggle + "New agent") is rendered by `AgentsListView` itself —
// the toggle is client URL state shared between header and body, so no `pageTitle` here.
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <AgentsListView orgId={orgId} projectId={projectId} envId={envId} />
      </React.Suspense>
    </PageContainer>
  );
}
