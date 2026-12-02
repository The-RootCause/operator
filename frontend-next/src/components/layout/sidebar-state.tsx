'use client';

/**
 * Sidebar mode state for `PlatformShell` — see `./CLAUDE.md`'s "Sidebar modes".
 *
 * - `preference` (`auto` | `expanded` | `collapsed`) is the persisted choice: seeded from the
 *   `platform-sidebar` cookie the server layout read, written back to that cookie on toggle.
 * - The *visual* mode is pure CSS: the shell root carries `data-sidebar-mode={preference}` and the
 *   `rail:` Tailwind variant (globals.css) resolves `auto` against the md/xl breakpoints, so SSR
 *   paints the right width before hydration.
 * - `isRail` is the same resolution in JS (matchMedia), for behaviour that CSS can't express —
 *   tooltips on rail items, popover placement, and which way the toggle flips. It is `false`
 *   until mounted (tooltips simply switch on after hydration).
 * - `mobileOpen` drives the < md overlay drawer.
 */

import { SIDEBAR_COOKIE, type SidebarPreference } from '@/components/layout/sidebar-cookie';
import { MEDIA, useMatchesMedia } from '@/hooks/use-matches-media';
import { usePathname } from 'next/navigation';
import * as React from 'react';

const MD_QUERY = MEDIA.md;
const XL_QUERY = MEDIA.xl;
const ONE_YEAR = 60 * 60 * 24 * 365;

interface SidebarState {
  preference: SidebarPreference;
  /** The sidebar currently renders as the collapsed icon rail (≥ md only). */
  isRail: boolean;
  /** Viewport is below md — the sidebar is the overlay drawer. */
  isMobile: boolean;
  toggle: () => void;
  mobileOpen: boolean;
  setMobileOpen: (open: boolean) => void;
}

const SidebarContext = React.createContext<SidebarState | null>(null);

export function resolveRail(preference: SidebarPreference, isMd: boolean, isXl: boolean) {
  if (!isMd) return false;
  if (preference === 'collapsed') return true;
  if (preference === 'expanded') return false;
  return !isXl;
}

export function SidebarStateProvider({
  initialPreference,
  children
}: {
  initialPreference: SidebarPreference;
  children: (preference: SidebarPreference) => React.ReactNode;
}) {
  const [preference, setPreference] = React.useState<SidebarPreference>(initialPreference);
  const [mobileOpen, setMobileOpen] = React.useState(false);
  // Close the mobile drawer on navigation (incl. the switchers' `router.push`) — adjusted during
  // render rather than in an effect, so the closed state lands in the same commit as the new page.
  const pathname = usePathname();
  const [lastPath, setLastPath] = React.useState(pathname);
  if (pathname !== lastPath) {
    setLastPath(pathname);
    setMobileOpen(false);
  }
  const isMd = useMatchesMedia(MD_QUERY);
  const isXl = useMatchesMedia(XL_QUERY);
  const isRail = resolveRail(preference, isMd, isXl);

  const toggle = React.useCallback(() => {
    if (!window.matchMedia(MD_QUERY).matches) {
      setMobileOpen((o) => !o);
      return;
    }
    const next: SidebarPreference = isRail ? 'expanded' : 'collapsed';
    setPreference(next);
    document.cookie = `${SIDEBAR_COOKIE}=${next}; path=/; max-age=${ONE_YEAR}; samesite=lax`;
  }, [isRail]);

  // ⌘B / Ctrl+B — the jump palette owns ⌘K; nothing else in the app binds B. Skipped while typing
  // in a field so the shortcut never eats a keystroke meant for an editor (Monaco binds ⌘B too).
  React.useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key.toLowerCase() !== 'b' || !(e.metaKey || e.ctrlKey) || e.altKey || e.shiftKey) return;
      const t = e.target as HTMLElement | null;
      if (t && (t.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(t.tagName) || t.closest('.monaco-editor'))) return;
      e.preventDefault();
      toggle();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [toggle]);

  // Leaving mobile width closes the drawer so it doesn't reappear on the next shrink.
  if (isMd && mobileOpen) setMobileOpen(false);

  const value = React.useMemo<SidebarState>(
    () => ({ preference, isRail, isMobile: !isMd, toggle, mobileOpen, setMobileOpen }),
    [preference, isRail, isMd, toggle, mobileOpen]
  );
  return <SidebarContext.Provider value={value}>{children(preference)}</SidebarContext.Provider>;
}

export function useSidebarState(): SidebarState {
  const ctx = React.useContext(SidebarContext);
  if (!ctx) throw new Error('useSidebarState must be used inside SidebarStateProvider');
  return ctx;
}

/** Inside the mobile drawer every rail-only behaviour is off (it always renders expanded). */
export const SidebarVariantContext = React.createContext<'docked' | 'drawer'>('docked');
