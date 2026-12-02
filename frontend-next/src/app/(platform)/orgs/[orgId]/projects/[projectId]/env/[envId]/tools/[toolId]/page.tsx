import PageContainer from '@/components/layout/page-container';
import { ToolEditorView } from '@/features/platform/tools/components/tool-editor-view';
import { Skeleton } from 'antd';
import { ensureFound } from '@/lib/platform-api/server-guards';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Tool Editor' };

type PageProps = {
  params: Promise<{ orgId: string; projectId: string; envId: string; toolId: string }>;
};

// No `pageTitle` — `ToolEditorView` renders its own header band (kind tile, slug, status, tabs),
// since the title and the active tab both depend on client state. Suspense boundary because the
// view reads `?tab=` via nuqs.
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId, toolId } = await params;
  // Unknown id → in-shell not-found state, not a client crash.
  // 'new' is the create route, not an id: skip the existence check.
  if (toolId !== 'new') await ensureFound(`/environments/${encodeURIComponent(envId)}/tools/${encodeURIComponent(toolId)}`);

  return (
    <PageContainer>
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 8 }} />}>
        <ToolEditorView orgId={orgId} projectId={projectId} envId={envId} toolId={toolId} />
      </React.Suspense>
    </PageContainer>
  );
}
