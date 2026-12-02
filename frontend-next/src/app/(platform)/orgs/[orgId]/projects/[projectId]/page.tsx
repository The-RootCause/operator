import PageContainer from '@/components/layout/page-container';
import { ProjectOverviewView } from '@/features/platform/projects/components/project-overview-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = {
  title: 'Agent Platform: Project Overview'
};

type PageProps = { params: Promise<{ orgId: string; projectId: string }> };

// Project overview — the view renders its own header (title is the project's name, client data).
export default async function Page({ params }: PageProps) {
  const { orgId, projectId } = await params;

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 6 }} />}>
        <ProjectOverviewView orgId={orgId} projectId={projectId} />
      </React.Suspense>
    </PageContainer>
  );
}
