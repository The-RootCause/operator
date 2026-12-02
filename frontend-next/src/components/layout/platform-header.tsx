'use client';

/**
 * Platform topbar — 2026-11 redesign (`Topbar.dc.html`): 52px bar on the page surface with a
 * hairline bottom border, the c1/c2/c3 breadcrumb on the left, then the "Search or jump to… ⌘K"
 * palette trigger and the theme-mode switch on the right.
 *
 * The project/environment `Select`s that used to live here moved into the sidebar (project
 * switcher card + branch pill — see `platform-sidebar.tsx`), matching the design.
 *
 * Responsive: below md a hamburger (left) opens the sidebar drawer; below lg the ⌘K field
 * collapses to a search icon button (see `jump-palette.tsx`); the breadcrumb collapses its
 * leading crumbs into a "…" menu (see `platform-breadcrumbs.tsx`).
 *
 * The canvas's two 20px icons on the right: `help` opens a small menu with the real keyboard
 * shortcut (⌘K → the jump palette) — the repo is private, so there's no public docs URL to link.
 * `notifications` has no backend at all, so that slot holds the theme-mode switch instead (same
 * size/colour/spacing as the canvas icon) rather than a dead bell.
 */

import { Icons } from '@/components/icons';
import { JumpPalette } from '@/components/layout/jump-palette';
import { PlatformBreadcrumbs } from '@/components/layout/platform-breadcrumbs';
import { useSidebarState } from '@/components/layout/sidebar-state';
import { startThemeTransition } from '@/lib/theme-transition';
import { Dropdown } from 'antd';
import { useTheme } from 'next-themes';
import * as React from 'react';

type ThemeMode = 'system' | 'light' | 'dark';

/** Canvas: bare 20px glyph, `--ink-3`, 16px from its neighbours (the header's `gap-4`). */
const ICON_BTN = 'text-ink-3 hover:text-ink flex size-5 items-center justify-center rounded-xs transition-colors';

function HelpMenu() {
  const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform);
  return (
    <Dropdown
      trigger={['click']}
      placement='bottomRight'
      menu={{
        items: [
          {
            key: 'shortcuts',
            type: 'group',
            label: 'Keyboard shortcuts',
            children: [
              {
                key: 'jump',
                label: (
                  <span className='flex items-center gap-6'>
                    Search or jump to…
                    <span className='ap-kbd ml-auto'>{isMac ? '⌘K' : 'Ctrl K'}</span>
                  </span>
                ),
                onClick: () =>
                  window.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true }))
              }
            ]
          }
        ]
      }}
    >
      <button type='button' aria-label='Help' title='Help' className={ICON_BTN}>
        <Icons.help size={20} />
      </button>
    </Dropdown>
  );
}

/** Plain antd `Dropdown` + native button — see git history for why not LobeHub's `ThemeSwitch`. */
function ThemeSwitch() {
  const { theme, setTheme } = useTheme();
  const [mounted, setMounted] = React.useState(false);
  // oxlint-disable-next-line react/set-state-in-effect -- SSR hydration guard for next-themes
  React.useEffect(() => setMounted(true), []);
  const mode: ThemeMode = !mounted ? 'light' : theme === 'dark' ? 'dark' : theme === 'light' ? 'light' : 'system';
  const Icon = mode === 'dark' ? Icons.moon : mode === 'light' ? Icons.sun : Icons.laptop;
  const setMode = (m: ThemeMode) => startThemeTransition(() => setTheme(m));

  return (
    <Dropdown
      trigger={['click']}
      menu={{
        selectedKeys: [mode],
        items: [
          { key: 'light', label: 'Light', icon: <Icons.sun size={14} />, onClick: () => setMode('light') },
          { key: 'dark', label: 'Dark', icon: <Icons.moon size={14} />, onClick: () => setMode('dark') },
          { key: 'system', label: 'System', icon: <Icons.laptop size={14} />, onClick: () => setMode('system') }
        ]
      }}
    >
      <button
        type='button'
        aria-label='Switch theme'
        title='Switch theme'
        className={ICON_BTN}
      >
        <Icon size={20} />
      </button>
    </Dropdown>
  );
}

function MobileMenuButton() {
  const { mobileOpen, setMobileOpen } = useSidebarState();
  return (
    <button
      type='button'
      aria-label='Open navigation'
      aria-expanded={mobileOpen}
      onClick={() => setMobileOpen(true)}
      className={`${ICON_BTN} -ml-1 md:hidden`}
    >
      <Icons.menu size={20} />
    </button>
  );
}

export function PlatformHeader() {
  return (
    <header className='bg-topbar border-border sticky top-0 z-20 flex h-topbar shrink-0 items-center gap-3 border-b px-4 md:gap-4 md:px-8'>
      <MobileMenuButton />
      <div className='min-w-0 flex-1'>
        <PlatformBreadcrumbs />
      </div>
      <JumpPalette />
      <HelpMenu />
      <ThemeSwitch />
    </header>
  );
}
