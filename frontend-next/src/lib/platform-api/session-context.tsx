'use client';

import * as React from 'react';
import type { PlatformSession } from './session';

/**
 * The server-fetched `/bff/session` (`(platform)/layout.tsx` → `getServerSession()`), handed to
 * client components so they can read the caller's org roles without a second request. Roles are
 * read live from the DB on every page load, so they're as fresh as the page.
 */
const SessionContext = React.createContext<PlatformSession | null>(null);

export function SessionProvider({ session, children }: { session: PlatformSession | null; children: React.ReactNode }) {
  return <SessionContext.Provider value={session}>{children}</SessionContext.Provider>;
}

export function usePlatformSession(): PlatformSession | null {
  return React.useContext(SessionContext);
}

/**
 * The current org's `{id, slug}`, provided by `orgs/[orgId]/layout.tsx` from its server-side
 * existence check, so `useOrgRole()` knows the caller's role on the very first (server) render —
 * no client round trip, so admin-only sections never fire a 403 during SSR.
 */
const OrgSlugContext = React.createContext<{ orgId: string; slug: string } | null>(null);

export function OrgSlugProvider({ orgId, slug, children }: { orgId: string; slug: string; children: React.ReactNode }) {
  const value = React.useMemo(() => ({ orgId, slug }), [orgId, slug]);
  return <OrgSlugContext.Provider value={value}>{children}</OrgSlugContext.Provider>;
}

/** The slug for `orgId` when the enclosing org layout provided it, else `undefined`. */
export function useProvidedOrgSlug(orgId: string | undefined): string | undefined {
  const ctx = React.useContext(OrgSlugContext);
  return ctx && orgId && ctx.orgId === orgId ? ctx.slug : undefined;
}
