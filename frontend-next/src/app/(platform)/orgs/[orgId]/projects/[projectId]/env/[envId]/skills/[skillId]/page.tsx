import PageContainer from '@/components/layout/page-container';
import { SkillEditorView } from '@/features/platform/skills/components/skill-editor-view';
import { ensureFound } from '@/lib/platform-api/server-guards';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Skill' };

type PageProps = {
  params: Promise<{ orgId: string; projectId: string; envId: string; skillId: string }>;
};

// No `pageTitle` — the editor renders its own header band (tile, name, status).
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId, skillId } = await params;
  // 'new' is the create route, not an id.
  if (skillId !== 'new') {
    await ensureFound(
      `/environments/${encodeURIComponent(envId)}/skills/${encodeURIComponent(skillId)}`
    );
  }

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 8 }} />}>
        <SkillEditorView orgId={orgId} projectId={projectId} envId={envId} skillId={skillId} />
      </React.Suspense>
    </PageContainer>
  );
}
