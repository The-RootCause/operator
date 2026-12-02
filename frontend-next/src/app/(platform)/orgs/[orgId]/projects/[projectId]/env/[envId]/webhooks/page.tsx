import PageContainer from '@/components/layout/page-container';
import { PageHeader } from '@/features/platform/settings/components/page-header';
import { CreateWebhookDrawerTrigger } from '@/features/platform/webhooks/components/create-webhook-drawer';
import { WebhooksTable } from '@/features/platform/webhooks/components/webhooks-table';
import { Skeleton } from 'antd';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Webhooks' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

export default async function Page({ params }: PageProps) {
  const { envId } = await params;

  return (
    <PageContainer>
      <PageHeader
        className='mb-5'
        title='Webhooks'
        description='Signed HTTP callbacks for conversation events.'
        action={<CreateWebhookDrawerTrigger envId={envId} />}
      />
      <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
        <WebhooksTable envId={envId} />
      </React.Suspense>
    </PageContainer>
  );
}
