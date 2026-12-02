import PageContainer from '@/components/layout/page-container';
import { ListPageHeader } from '@/features/platform/agents/components/page-header';
import { SkillsPageActions, SkillsTable } from '@/features/platform/skills/components/skills-table';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Skills' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

// Client-rendered list: a 404 from GET …/skills means "no skills library on this backend", which
// hides "New skill" (SkillsPageActions) and swaps the table for a notice.
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;

  return (
    <PageContainer>
      <div className='flex flex-col gap-5'>
        <ListPageHeader
          title='Skills'
          description='Reusable SKILL.md instructions agents load on demand — the model sees each description and activates a skill when it fits.'
          actions={
            <SkillsPageActions
              envId={envId}
              newHref={`/orgs/${orgId}/projects/${projectId}/env/${envId}/skills/new`}
            />
          }
        />
        <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
          <SkillsTable orgId={orgId} projectId={projectId} envId={envId} />
        </React.Suspense>
      </div>
    </PageContainer>
  );
}
