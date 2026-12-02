import { ensureFound } from '@/lib/platform-api/server-guards';
import type { Project } from '@/types/platform';
import type * as React from 'react';

/** Unknown project, or one of another org than the URL's → `notFound()` (see `../../layout.tsx`). */
export default async function ProjectLayout({
  children,
  params
}: {
  children: React.ReactNode;
  params: Promise<{ orgId: string; projectId: string }>;
}) {
  const { orgId, projectId } = await params;
  await ensureFound<Project>(
    `/projects/${encodeURIComponent(projectId)}`,
    (p) => !p.organizationId || p.organizationId === orgId
  );
  return children;
}
