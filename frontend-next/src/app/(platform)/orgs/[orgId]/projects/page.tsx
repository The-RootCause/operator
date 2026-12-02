import PageContainer from '@/components/layout/page-container';
import { CreateProjectDrawerTrigger } from '@/features/platform/projects/components/create-project-drawer';
import { ProjectsListView } from '@/features/platform/projects/components/projects-list-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = {
  title: 'Agent Platform: Projects'
};

type PageProps = { params: Promise<{ orgId: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId } = await params;

  return (
    <PageContainer
      pageTitle='Projects'
      pageDescription='Each project holds its own agents, tools and environments.'
      pageHeaderAction={<CreateProjectDrawerTrigger orgId={orgId} />}
    >
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <ProjectsListView orgId={orgId} />
      </React.Suspense>
    </PageContainer>
  );
}
