import PageContainer from '@/components/layout/page-container';
import { ConversationsListView } from '@/features/platform/conversations/components/conversations-list-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Conversations' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;

  return (
    // The view renders its own header (34px title + optional "Open traces" link).
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <ConversationsListView orgId={orgId} projectId={projectId} envId={envId} />
      </React.Suspense>
    </PageContainer>
  );
}
