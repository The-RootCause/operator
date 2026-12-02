import { ManageConnectionRoute } from '@/features/platform/connections/components/connection-wizard-route';

export const metadata = { title: 'Agent Platform: Connection' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; connectionId: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, connectionId } = await params;
  return <ManageConnectionRoute orgId={orgId} projectId={projectId} connectionId={connectionId} />;
}
