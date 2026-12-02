import PageContainer from '@/components/layout/page-container';
import { PageHeader } from '@/features/platform/settings/components/page-header';
import { AddModelConfigButton, ModelsPageDescription } from '@/features/platform/model-configs/components/add-model-config-button';
import { ModelConfigsView } from '@/features/platform/model-configs/components/model-configs-view';
import { Skeleton } from 'antd';
import { ensureFound } from '@/lib/platform-api/server-guards';
import { redirect } from 'next/navigation';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Model Config Editor' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; modelConfigId: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, modelConfigId } = await params;
  // New models are added through a language-model connection now (Models & data wizard), so a
  // config is never created outside a connection. Existing configs keep this editor.
  if (modelConfigId === 'new') redirect(`/orgs/${orgId}/projects/${projectId}/models?type=LANGUAGE_MODEL`);
  // Unknown id (or another project's — the backend scopes the lookup to `projectId`) → in-shell
  // not-found state, not the "Edit model" modal stuck on its skeleton.
  await ensureFound(`/projects/${encodeURIComponent(projectId)}/model-configs/${encodeURIComponent(modelConfigId)}`);

  return (
    <PageContainer>
      <PageHeader
        className='mb-5'
        title='Models'
        description={<ModelsPageDescription projectId={projectId} />}
        action={<AddModelConfigButton orgId={orgId} projectId={projectId} />}
      />
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <ModelConfigsView orgId={orgId} projectId={projectId} modelConfigId={modelConfigId} />
      </React.Suspense>
    </PageContainer>
  );
}
