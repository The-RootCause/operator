'use client';

import { PlatformHeader } from '@/components/layout/platform-header';
import { PlatformSidebar } from '@/components/layout/platform-sidebar';
import type { SidebarPreference } from '@/components/layout/sidebar-cookie';
import { SidebarStateProvider } from '@/components/layout/sidebar-state';
import { TooltipProvider } from '@/components/ui/tooltip';
import { UNAUTHORIZED_EVENT } from '@/lib/platform-api/client';
import { loginPathWithNext } from '@/lib/platform-api/next-path';
import { useModalInitialFocus } from './use-modal-initial-focus';
import * as React from 'react';

/**
 * A 401 from any client-side API call (`apiFetch` / `platformApi` fire `UNAUTHORIZED_EVENT`) means
 * the session ended while the page was open: go to `/login?next=<this page>&error=session_expired`
 * once, so signing in again lands back here. Nothing listened for this event before.
 */
function useRedirectOnUnauthorized() {
  React.useEffect(() => {
    let sent = false;
    const onUnauthorized = () => {
      if (sent) return;
      sent = true;
      const here = `${window.location.pathname}${window.location.search}`;
      window.location.assign(loginPathWithNext(here, { error: 'session_expired' }));
    };
    window.addEventListener(UNAUTHORIZED_EVENT, onUnauthorized);
    return () => window.removeEventListener(UNAUTHORIZED_EVENT, onUnauthorized);
  }, []);
}

/**
 * Chrome for the real platform pages (`src/app/(platform)/orgs/[orgId]/...`) — 2026-11 redesign:
 * a collapsible sidebar (`platform-sidebar.tsx` — 232px expanded, 60px icon rail, or a < md
 * overlay drawer; see ./CLAUDE.md's "Sidebar modes") beside a column holding the 52px topbar
 * (`platform-header.tsx`) and the scrolling page area, all edge-to-edge on the `--background`
 * page surface. Plain flex layout now (antd `Layout`/`Layout.Sider` no longer needed — the
 * sidebar is Tailwind-styled to match the design component exactly).
 *
 * `#platform-main-content` stays the scroll container (some pages/sticky bars rely on it).
 * `TooltipProvider`: the shadcn/TanStack data-table kit's `TruncatedCell` needs exactly one
 * base-ui `Tooltip.Provider` ancestor — mounted once here.
 * `userEmail` is threaded down from `(platform)/layout.tsx`'s `getServerSession()`;
 * `sidebarPreference` from the same layout's read of the `platform-sidebar` cookie, so the root's
 * `data-sidebar-mode` (which the `rail:` CSS variant keys off) is right in the SSR HTML.
 */
export function PlatformShell({
  children,
  userEmail,
  userName,
  sidebarPreference = 'auto'
}: {
  children: React.ReactNode;
  userEmail?: string;
  userName?: string;
  sidebarPreference?: SidebarPreference;
}) {
  useRedirectOnUnauthorized();
  useModalInitialFocus();
  return (
    <SidebarStateProvider initialPreference={sidebarPreference}>
      {(preference) => (
        <div
          data-sidebar-mode={preference}
          className='bg-background text-foreground flex h-dvh overflow-hidden'
        >
          <TooltipProvider delay={0}>
            <PlatformSidebar userEmail={userEmail} userName={userName} />
            <div className='flex min-w-0 flex-1 flex-col'>
              <PlatformHeader />
              <main
                id='platform-main-content'
                tabIndex={-1}
                className='flex min-h-0 min-w-0 flex-1 flex-col overflow-y-auto outline-none'
              >
                {children}
              </main>
            </div>
          </TooltipProvider>
        </div>
      )}
    </SidebarStateProvider>
  );
}
