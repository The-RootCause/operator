import PageContainer from '@/components/layout/page-container';
import { Icons } from '@/components/icons';
import { ListPageHeader, PRIMARY_LINK_BUTTON } from '@/features/platform/agents/components/page-header';
import { ToolsTable } from '@/features/platform/tools/components/tools-table';
import { Skeleton } from 'antd';
import Link from 'next/link';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Tools' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;

  return (
    <PageContainer>
      {/* Own header rather than PageContainer's — the canvas sets the title at
          line-height 1 with an 8px gap and a 20px rhythm between every block. */}
      <div className='flex flex-col gap-5'>
        <ListPageHeader
          title='Tools'
          description='Actions your agents can take: HTTP requests, MCP servers and built-ins.'
          actions={
            <Link href={`/orgs/${orgId}/projects/${projectId}/env/${envId}/tools/new`} className={PRIMARY_LINK_BUTTON}>
              <Icons.add size={17} />
              New tool
            </Link>
          }
        />
        <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
          <ToolsTable orgId={orgId} projectId={projectId} envId={envId} />
        </React.Suspense>
      </div>
    </PageContainer>
  );
}
