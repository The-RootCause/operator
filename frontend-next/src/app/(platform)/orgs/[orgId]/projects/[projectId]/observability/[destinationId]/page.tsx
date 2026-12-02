import { ObservabilityManageRoute } from '@/features/platform/observability/components/destination-wizard-route';

export const metadata = { title: 'Agent Platform: Observability destination' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; destinationId: string }> };

/** Full-page observability destination wizard (manage: prefilled, Delete available). */
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, destinationId } = await params;
  return <ObservabilityManageRoute orgId={orgId} projectId={projectId} destinationId={destinationId} />;
}
