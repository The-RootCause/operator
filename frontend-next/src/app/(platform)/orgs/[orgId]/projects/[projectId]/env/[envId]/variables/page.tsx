import { EnvironmentVariablesView } from '@/features/platform/environment-variables/components/environment-variables-view';

export const metadata = { title: 'Agent Platform: Variables' };

type PageProps = { params: Promise<{ orgId: string; projectId: string; envId: string }> };

// `EnvironmentVariablesView` renders its own `PageContainer` — the header action switches with the
// active namespace tab, which only the client view knows.
export default async function Page({ params }: PageProps) {
  const { orgId, projectId, envId } = await params;

  return <EnvironmentVariablesView orgId={orgId} projectId={projectId} envId={envId} />;
}
