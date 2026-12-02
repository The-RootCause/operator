import PageContainer from '@/components/layout/page-container';
import { OrgOverviewView } from '@/features/platform/orgs/components/org-overview-view';
import { getServerSession } from '@/lib/platform-api/session';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = {
  title: 'Agent Platform: Organization'
};

type PageProps = { params: Promise<{ orgId: string }> };

// 20 Organization — the view renders its own header (title is the org's name, client data); the
// session email feeds the "Members" card (there is no members API).
export default async function Page({ params }: PageProps) {
  const { orgId } = await params;
  const session = await getServerSession();

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 6 }} />}>
        <OrgOverviewView
          orgId={orgId}
          userEmail={session?.user?.email}
          userName={(session?.user as { name?: string } | undefined)?.name}
        />
      </React.Suspense>
    </PageContainer>
  );
}
