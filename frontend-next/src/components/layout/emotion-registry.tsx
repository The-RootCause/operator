'use client';

import createCache from '@emotion/cache';
import { CacheProvider, type EmotionCache } from '@emotion/react';
import { useServerInsertedHTML } from 'next/navigation';
import * as React from 'react';

/**
 * SSR registry for the *ambient* `@emotion/react` cache — the one `Global` (and anything else
 * built on `@emotion/react`/`@emotion/styled` with no explicit `<CacheProvider>` of its own) reads
 * by default. This is the fix for the `/(platform)/orgs/**` hydration mismatch documented in
 * ../../../CLAUDE.md and this directory's CLAUDE.md's "Known issue" section.
 *
 * Root cause (found by reading `node_modules/@emotion/react/src/global.tsx` and
 * `node_modules/antd-style/es/factories/createGlobalStyle.js`): `@lobehub/ui`'s `ThemeProvider`
 * always renders an internal `EssentialStyle` component (independent of `enableGlobalStyle` — see
 * `node_modules/@lobehub/ui/es/ThemeProvider/GlobalStyle/essential.mjs`'s own comment), which is
 * `antd-style`'s `createGlobalStyle(...)` — literally `<Global styles={...} />` from
 * `@emotion/react`, using whatever cache the ambient `@emotion/react` context provides (no cache
 * was ever supplied for this app, so it fell back to `@emotion/react`'s lazily-created default).
 * `Global`'s render is *environment-branched*, not just class-name-different:
 *   - Server (`!isBrowser`): returns a real `<style data-emotion="css-global ...">` element
 *     inline in the tree — this is what showed up as the `-` (server) side of the hydration diff.
 *   - Client (`isBrowser`): always returns `null` and inserts the rule imperatively via
 *     `useInsertionEffect` instead — this is the `+` (client) side, a `null` in exactly the spot
 *     antd's `App` component (LobeHub's `ThemeProvider` wraps children in antd's `App` for its
 *     message/notification/modal context — `node_modules/antd/es/app/App.js`) then reconciles,
 *     producing the reported `<div class="ant-app...">` appearing where the server's `<style>`
 *     tag was expected to hydrate against.
 * This divergence is intentional in `@emotion/react`'s design, but only hydration-safe when paired
 * with SSR critical-CSS extraction (`cache.compat = true` + flushing `cache.inserted`) — which
 * `antd-style` doesn't ship an App Router version of (`extractStaticStyle` is
 * `renderToString`-only, see root CLAUDE.md). This component supplies that missing piece directly
 * against `@emotion/react`/`@emotion/cache`, mirroring `@ant-design/nextjs-registry`'s
 * `AntdRegistry` (which solves the identical class of problem for the separate
 * `@ant-design/cssinjs` cache antd's own components use — see `node_modules/
 * @ant-design/nextjs-registry`'s `AntdRegistry.js` for the parallel pattern).
 *
 * `cache.compat = true` is the actual fix: with it set, `Global`'s `shouldCache` branch is true,
 * so it renders `null` on the server too (matching the client's `null`) while still recording the
 * rule into `cache.inserted` — only *where* the CSS text ends up changes. `useServerInsertedHTML`
 * flushes whatever was inserted during each render pass into a `<style>` tag Next places in
 * `<head>`, outside the hydrated body tree, so there's nothing left for hydration to diff.
 *
 * Scope check: `@lobehub/ui`'s other components style themselves through `antd-style`'s own
 * per-instance cache (`antd-style/es/functions/createInstance.js`'s `createEmotion(...)`, tracked
 * on a separate global `cacheManager`) — a different cache than the ambient one this registry
 * patches. Verified nothing else in `@lobehub/ui`/`antd-style`/`antd` imports `@emotion/react`'s
 * `Global`/`css`/`styled` directly (`grep -rl "from '@emotion/react'"` across all three only hits
 * `createGlobalStyle.js` and `setupStyled.js`, and the latter only reads `ThemeContext`/
 * `ThemeProvider`, not the style cache) — so this registry's effect is scoped to exactly the
 * `Global`-based styles that were actually causing the mismatch.
 */
export function EmotionRegistry({ children }: { children: React.ReactNode }) {
  const [{ cache, flush }] = React.useState(() => {
    const cache: EmotionCache = createCache({ key: 'lobe-global' });
    cache.compat = true;
    const prevInsert = cache.insert;
    let inserted: string[] = [];
    cache.insert = (...args) => {
      const serialized = args[1];
      if (cache.inserted[serialized.name] === undefined) {
        inserted.push(serialized.name);
      }
      return prevInsert(...args);
    };
    const flush = () => {
      const prevInserted = inserted;
      inserted = [];
      return prevInserted;
    };
    return { cache, flush };
  });

  useServerInsertedHTML(() => {
    const names = flush();
    if (names.length === 0) return null;
    let styles = '';
    for (const name of names) {
      styles += cache.inserted[name];
    }
    return (
      <style
        key={cache.key}
        data-emotion={`${cache.key} ${names.join(' ')}`}
        dangerouslySetInnerHTML={{ __html: styles }}
      />
    );
  });

  return <CacheProvider value={cache}>{children}</CacheProvider>;
}
