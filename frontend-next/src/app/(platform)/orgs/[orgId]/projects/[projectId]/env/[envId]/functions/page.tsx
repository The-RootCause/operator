import PageContainer from '@/components/layout/page-container';
import { Icons } from '@/components/icons';
import {
  ListPageHeader,
  PRIMARY_LINK_BUTTON
} from '@/features/platform/agents/components/page-header';
import { FunctionsTable } from '@/features/platform/functions/components/functions-table';
import { Skeleton } from 'antd';
import Link from 'next/link';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Functions' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;

  return (
    <PageContainer>
      <div className='flex flex-col gap-5'>
        <ListPageHeader
          title='Functions'
          description='Deterministic step pipelines that run when a transcript ends, times out or a handoff ends — or on demand.'
          actions={
            <Link
              href={`/orgs/${orgId}/projects/${projectId}/env/${envId}/functions/new`}
              className={PRIMARY_LINK_BUTTON}
            >
              <Icons.add size={17} />
              New function
            </Link>
          }
        />
        <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
          <FunctionsTable orgId={orgId} projectId={projectId} envId={envId} />
        </React.Suspense>
      </div>
    </PageContainer>
  );
}
