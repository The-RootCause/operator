import PageContainer from '@/components/layout/page-container';
import { FunctionEditorView } from '@/features/platform/functions/components/function-editor-view';
import { ensureFound } from '@/lib/platform-api/server-guards';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Function' };

type PageProps = {
  params: Promise<{ orgId: string; projectId: string; envId: string; functionId: string }>;
};

// No `pageTitle` — the editor renders its own header band (tile, name, status, tabs). Suspense
// because the view reads `?tab=` / `?run=` via nuqs.
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId, functionId } = await params;
  // 'new' is the create route, not an id.
  if (functionId !== 'new') {
    await ensureFound(
      `/environments/${encodeURIComponent(envId)}/functions/${encodeURIComponent(functionId)}`
    );
  }

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 8 }} />}>
        <FunctionEditorView
          orgId={orgId}
          projectId={projectId}
          envId={envId}
          functionId={functionId}
        />
      </React.Suspense>
    </PageContainer>
  );
}
