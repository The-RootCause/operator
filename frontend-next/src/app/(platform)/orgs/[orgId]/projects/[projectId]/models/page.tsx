import { ModelsDataView } from '@/features/platform/connections/components/models-data-view';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Models & data' };

type PageProps = { params: Promise<{ orgId: string; projectId: string }> };

/**
 * Models & data — replaces the old model-configs list here. The per-config editor is
 * still reachable at `models/[modelConfigId]` (ModelConfigsView with that config's modal open).
 */
export default async function Page({ params }: PageProps) {
  const { orgId, projectId } = await params;
  return (
    <React.Suspense>
      <ModelsDataView orgId={orgId} projectId={projectId} />
    </React.Suspense>
  );
}
