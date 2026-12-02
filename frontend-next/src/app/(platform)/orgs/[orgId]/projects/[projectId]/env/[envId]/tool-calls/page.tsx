import { ToolCallHistoryView } from '@/features/platform/tool-call-history/components/tool-call-history-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Tool Calls' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

// Full-bleed (no `PageContainer`): the view renders its own title + a right-hand detail pane
// running the full height of the content area.
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;

  return (
    <React.Suspense
      fallback={
        <div className='px-8 py-7'>
          <Skeleton active paragraph={{ rows: 4 }} />
        </div>
      }
    >
      <ToolCallHistoryView orgId={orgId} projectId={projectId} envId={envId} />
    </React.Suspense>
  );
}
