'use client';

/**
 * Platform sidebar — 2026-11 redesign (design canvas `Sidebar.dc.html`): a 232px panel on the
 * `--sidebar` surface with, top to bottom:
 *
 * 1. Brand row — the italic "a" tile + "Agent Platform".
 * 2. Project switcher card — initials tile, project name, org name; opens an antd `Dropdown`
 *    listing the org's real projects (same project→default-environment navigation the old header
 *    `ProjectEnvironmentSwitcher` used) plus links to the org overview / all projects. With no
 *    project selected it shows the org instead.
 * 3. Branch pill (inverse/dark) — the current environment's name + branch, opening a `Dropdown`
 *    of the project's environments. Switching keeps you in the same section (e.g. Agents) when
 *    that section exists in every environment.
 * 4. Nav groups — Build / Observe / Ship / Project / Organization, with live count badges from
 *    the same query options each list page uses (React Query dedupes). On project-level routes
 *    (no `envId` in the URL) environment links target the project's default environment — see
 *    `usePlatformScope`.
 * 5. User footer — initials avatar + the real session email (`GET /bff/session`, threaded down
 *    from `(platform)/layout.tsx`); menu has the theme mode switch and sign-out (`POST /auth/logout`
 *    via `auth-client.ts`). No fabricated menu items.
 *
 * Three modes (see ./CLAUDE.md's "Sidebar modes"): expanded 232px, the 60px icon rail (`rail:`
 * variant — labels hidden, tooltips on hover/focus, counts as corner badges, the switchers and
 * user menu as compact triggers opening the same dropdowns), and below md an overlay drawer
 * (`Sheet`, always expanded, closes on navigate). State lives in `sidebar-state.tsx`.
 *
 * antd `Dropdown` (not base-ui menus) is deliberate: base-ui `Menu` + the data-table `Popover`
 * on the same page hit a real infinite-render loop earlier (see ./CLAUDE.md).
 */

import { SidebarVariantContext, useSidebarState } from '@/components/layout/sidebar-state';
import { Sheet, SheetContent, SheetDescription, SheetTitle } from '@/components/ui/sheet';
import { SidebarBody } from './platform-sidebar-nav';

export function PlatformSidebar({
  userEmail,
  userName
}: {
  userEmail?: string;
  userName?: string;
}) {
  // Close-on-navigate lives in `SidebarStateProvider` (it watches the pathname).
  const { mobileOpen, setMobileOpen } = useSidebarState();

  return (
    <>
      <aside
        aria-label='Sidebar'
        className='bg-sidebar border-sidebar-border rail:w-sidebar-collapsed hidden h-full w-sidebar shrink-0 flex-col overflow-hidden border-r transition-[width] duration-(--duration-base) ease-(--ease-standard) motion-reduce:transition-none md:flex'
      >
        <SidebarBody userEmail={userEmail} userName={userName} />
      </aside>
      {/* < md: overlay drawer (backdrop, focus trap and Escape come from the base-ui Dialog). */}
      <Sheet open={mobileOpen} onOpenChange={setMobileOpen}>
        <SheetContent
          side='left'
          showCloseButton={false}
          className='bg-sidebar data-[side=left]:w-sidebar-drawer gap-0 p-0 data-[side=left]:max-w-[85vw] md:hidden'
        >
          <SheetTitle className='sr-only'>Navigation</SheetTitle>
          <SheetDescription className='sr-only'>
            Project, environment and page navigation
          </SheetDescription>
          <SidebarVariantContext.Provider value='drawer'>
            <SidebarBody userEmail={userEmail} userName={userName} />
          </SidebarVariantContext.Provider>
        </SheetContent>
      </Sheet>
    </>
  );
}
