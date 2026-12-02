import { ConnectionWizardRoute } from '@/features/platform/connections/components/connection-wizard-route';

export const metadata = { title: 'Agent Platform: Connect' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; type: string; provider: string }> };

export default async function Page({ params }: PageProps) {
  const { orgId, projectId, type, provider } = await params;
  return <ConnectionWizardRoute orgId={orgId} projectId={projectId} typeSlug={type} provider={provider.toUpperCase()} />;
}
