/**
 * One global theme (2026-11 redesign) — values live in `src/styles/tokens.ts`. The multi-preset
 * selector from the vendored template was removed; `DEFAULT_THEME` is kept only because the root
 * layout still stamps `data-theme` on <html> (harmless, nothing keys off it anymore).
 */
export const DEFAULT_THEME = 'agent-platform';

export const THEMES = [
  {
    name: 'Agent Platform',
    value: 'agent-platform'
  }
];
