import * as React from 'react';

/** Tailwind's default breakpoints, as min-width media queries. */
export const MEDIA = {
  sm: '(min-width: 40rem)',
  md: '(min-width: 48rem)',
  lg: '(min-width: 64rem)',
  xl: '(min-width: 80rem)'
} as const;

/**
 * `window.matchMedia(query).matches`, live. `serverValue` is what SSR and the hydration pass see
 * (default `true` = assume a desktop viewport, so desktop never flashes; narrow viewports correct
 * themselves right after hydration).
 */
export function useMatchesMedia(query: string, serverValue = true) {
  return React.useSyncExternalStore(
    (cb) => {
      const mql = window.matchMedia(query);
      mql.addEventListener('change', cb);
      return () => mql.removeEventListener('change', cb);
    },
    () => window.matchMedia(query).matches,
    () => serverValue
  );
}
