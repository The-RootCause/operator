import { ensureFound } from '@/lib/platform-api/server-guards';
import { OrgSlugProvider } from '@/lib/platform-api/session-context';
import type { Organization } from '@/types/platform';
import type * as React from 'react';

/**
 * Unknown org id (or an org the caller isn't a member of — the backend answers both with 404) →
 * Next `notFound()` → `(platform)/not-found.tsx`, inside the shell, instead of every page below
 * crashing or skeleton-looping on its own 404s. Layouts persist across child navigations,
 * so this runs once per org, not per page.
 */
export default async function OrgLayout({
  children,
  params
}: {
  children: React.ReactNode;
  params: Promise<{ orgId: string }>;
}) {
  const { orgId } = await params;
  const org = await ensureFound<Organization>(`/orgs/${encodeURIComponent(orgId)}`);
  // Hands the slug to `useOrgRole()` so roles are known on the server render too.
  return org?.slug ? (
    <OrgSlugProvider orgId={orgId} slug={org.slug}>
      {children}
    </OrgSlugProvider>
  ) : (
    children
  );
}
