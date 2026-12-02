import { LobeAntdProvider } from '@/components/layout/lobe-antd-provider';
import { PlatformShell } from '@/components/layout/platform-shell';
import { SIDEBAR_COOKIE, parseSidebarPreference } from '@/components/layout/sidebar-cookie';
import { currentRequestPath, getServerSession, loginUrl } from '@/lib/platform-api/session';
import { SessionProvider } from '@/lib/platform-api/session-context';
import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { redirect } from 'next/navigation';

export const metadata: Metadata = {
  title: 'Agent Platform',
  description: 'Voiceflow-alternative AI agent platform'
};

/**
 * Shell for the real platform domain routes (`orgs/[orgId]/...`) — see
 * `../../../CLAUDE.md`'s "Routing + shell" section. Mirrors `../dashboard/layout.tsx`'s
 * session gate (this app never holds a token — `getServerSession()` checks the Java backend's
 * `/bff/session`) but wires up `PlatformShell` (dynamic org/project/env-aware sidebar +
 * breadcrumb header) instead of the template's static `LobeDashboardShell`. Reuses
 * `LobeAntdProvider` as-is (shared antd/LobeHub SSR registry + theme bridge) — do not modify that
 * file, `/dashboard` depends on it too.
 */
export default async function PlatformLayout({ children }: { children: React.ReactNode }) {
  const session = await getServerSession();
  if (!session) {
    // Keep the deep link: `/login?next=<this page>` brings the visitor back after sign-in.
    redirect(loginUrl(await currentRequestPath()));
  }
  // Sidebar mode (expanded / icon rail / auto) — read here so SSR renders the right width.
  const sidebarPreference = parseSidebarPreference((await cookies()).get(SIDEBAR_COOKIE)?.value);
  return (
    <SessionProvider session={session}>
    <LobeAntdProvider>
      {/* `name` isn't on `PlatformSession`'s type (session.ts is owned by the auth work), but the
          new `/bff/session` payload carries it — read defensively, fall back to the email. */}
      <PlatformShell
        userEmail={session.user?.email}
        userName={(session.user as { name?: string } | undefined)?.name}
        sidebarPreference={sidebarPreference}
      >
        {children}
      </PlatformShell>
    </LobeAntdProvider>
    </SessionProvider>
  );
}
