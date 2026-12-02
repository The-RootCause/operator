import { MergeView } from '@/features/platform/merge/components/merge-view';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Changes' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

// The merge view owns its own full-bleed header + three-pane layout (no PageContainer),
// so its column borders can run edge to edge like the design.
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;

  return (
    <React.Suspense
      fallback={
        <div className='px-8 py-7'>
          <Skeleton active paragraph={{ rows: 6 }} />
        </div>
      }
    >
      <MergeView orgId={orgId} projectId={projectId} envId={envId} />
    </React.Suspense>
  );
}
