/**
 * Sidebar preference cookie — shared by the server layout (`(platform)/layout.tsx` reads it via
 * `cookies()` so SSR renders the right sidebar width, no layout shift) and the client
 * (`sidebar-state.tsx` writes it on toggle). See `./CLAUDE.md`'s "Sidebar modes".
 *
 * `auto` (cookie absent) = expanded at ≥ xl (1280px), icon rail between md and xl.
 * `expanded` / `collapsed` = the user's explicit choice, honoured at every width ≥ md.
 */
export const SIDEBAR_COOKIE = 'platform-sidebar';

export type SidebarPreference = 'auto' | 'expanded' | 'collapsed';

export function parseSidebarPreference(value: string | undefined | null): SidebarPreference {
  return value === 'expanded' || value === 'collapsed' ? value : 'auto';
}
