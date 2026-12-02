import PageContainer from '@/components/layout/page-container';
import { EnvironmentOverviewView } from '@/features/platform/environments/components/environment-overview-view';
import { getServerSession } from '@/lib/platform-api/session';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Environment Overview' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

// 04 — the view renders its own header (a greeting with the signed-in user's first name).
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;
  const session = await getServerSession();

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 6 }} />}>
        <EnvironmentOverviewView
          orgId={orgId}
          projectId={projectId}
          envId={envId}
          userName={(session?.user as { name?: string } | undefined)?.name}
        />
      </React.Suspense>
    </PageContainer>
  );
}
