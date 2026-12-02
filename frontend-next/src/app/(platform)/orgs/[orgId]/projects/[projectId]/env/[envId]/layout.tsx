import { ensureFound } from '@/lib/platform-api/server-guards';
import type { Environment } from '@/types/platform';
import type * as React from 'react';

/** Unknown environment, or one of another project than the URL's → `notFound()` (see `orgs/[orgId]/layout.tsx`). */
export default async function EnvironmentLayout({
  children,
  params
}: {
  children: React.ReactNode;
  params: Promise<{ projectId: string; envId: string }>;
}) {
  const { projectId, envId } = await params;
  await ensureFound<Environment>(
    `/environments/${encodeURIComponent(envId)}`,
    (e) => !e.projectId || e.projectId === projectId
  );
  return children;
}
