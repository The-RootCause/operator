import { ObservabilityConnectRoute } from '@/features/platform/observability/components/destination-wizard-route';

export const metadata = { title: 'Agent Platform: Connect observability' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; preset: string }> };

/** Full-page observability destination wizard (new), on the shared connection-wizard shell. */
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, preset } = await params;
  return <ObservabilityConnectRoute orgId={orgId} projectId={projectId} presetId={preset} />;
}
