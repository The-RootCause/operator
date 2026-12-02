# CLAUDE.md — `src/components/layout/`

`platform-*` is the only shell (the template's demo `lobe-*` shell, `components/kbar/**` and
`config/nav-config.ts` are gone). It shares `LobeAntdProvider` (see "Shared" below).

## `platform-*` — serves `/(platform)/orgs/**`

The shell does not use antd `Layout`/`Sider`/`Menu`.
`platform-shell.tsx` is a plain flex frame; `platform-sidebar.tsx` is a Tailwind-styled 232px panel
(brand row → project switcher card (antd `Dropdown` of the org's projects) → dark env "branch pill"
(`Dropdown` of the project's environments, keeps the current section when switching) → Build /
Observe / Ship / Project / Organization nav groups with live counts → user footer with theme +
sign-out menu). PROJECT = Models (connection count) · Integrations (human handoff) · Observability
(OTLP trace destinations, count = enabled ones) · Org settings; the ⌘K palette lists the same
project pages under "This project", and the breadcrumbs special-case Models & data and
Observability (`<project> / Observability / Connect Braintrust`). On project-level routes the env-scoped nav targets the project's default
environment (`use-platform-scope.ts`). `platform-header.tsx` is the 52px topbar: last-3-crumbs
breadcrumb (`platform-breadcrumbs.tsx`, names resolved from cached list queries), the ⌘K jump
palette (`jump-palette.tsx`, navigation only — no backend search endpoint), and the theme switch.
The project/environment `Select`s formerly in the header now live in the sidebar. Design tokens: `styles/theme.css` (single source — see
`frontend-next/CLAUDE.md`'s "Theme" section); antd theme: `lobe-antd-provider.tsx`'s
`buildAntdTheme`, built at runtime from the computed CSS variables. Shared primitives: `components/platform/ds.tsx`.

### Sidebar modes & responsive shell

The 232px sidebar is collapsible (`sidebar-state.tsx` = state/shortcut, `sidebar-cookie.ts` =
cookie name + parser shared with the server layout, `platform-sidebar.tsx` = rendering — the
entry point; its pieces live in `platform-sidebar-hooks.ts` (nav types, count/ahead/rail hooks),
`platform-sidebar-controls.tsx` (toggle, brand row, project switcher, branch pill) and
`platform-sidebar-nav.tsx` (nav links, user footer, `SidebarBody`)):

| Mode | When | What renders |
| --- | --- | --- |
| **Expanded** (`--sidebar-width` 232px) | ≥ xl (1280px) with no saved choice, or the user chose `expanded` (any width ≥ md) | The full sidebar, plus a collapse toggle (`left_panel_close`) at the right of the brand row. |
| **Icon rail** (`--sidebar-width-collapsed` 60px) | md…xl (768–1279px) with no saved choice, or the user chose `collapsed` (any width ≥ md) | Icons only. Labels show as right-side tooltips on hover/focus (shadcn/base-ui `Tooltip`, enabled only in rail mode). Counts become small corner badges (none for 0, `99+` cap). Group labels become hairlines. The project switcher and env pill shrink to 36px compact triggers that open the same antd `Dropdown`s (placement `rightTop`). The user footer shrinks to the avatar button (`rightBottom`). |
| **Drawer** (`--sidebar-width-drawer` 280px, max 85vw) | < md (768px) | The docked `<aside>` is `hidden`. A hamburger in the topbar opens the same `SidebarBody`, always expanded, in a left `Sheet` (base-ui Dialog: backdrop, focus trap, Escape). It closes on navigation (pathname watched in the provider, plus `onClick` on nav links) and when the viewport grows past md. In the drawer the antd dropdowns use `getPopupContainer` → the sheet, so they stay inside the focus trap and a menu click doesn't count as an outside press. |

- **Persistence**: the `platform-sidebar` cookie (`expanded` | `collapsed`; absent = `auto`), path
  `/`, 1 year. `(platform)/layout.tsx` reads it with `cookies()` and passes `sidebarPreference` to
  `PlatformShell`, which puts `data-sidebar-mode` on the shell root. The **visual** mode is
  pure CSS: the `rail:` custom variant in `globals.css` resolves `collapsed` at ≥ md and `auto`
  between md and xl, so the SSR HTML already has the right width (no layout shift, no flash).
  JS (`useSidebarState().isRail`, via `useMatchesMedia` from `hooks/use-matches-media.ts`) only
  drives behaviour CSS can't: tooltips, dropdown placement, and which way the toggle flips.
- **Toggle**: the brand-row button, or **⌘B / Ctrl+B** (`aria-keyshortcuts`). It's ignored while
  focus is in an input/textarea/select/contenteditable/Monaco (Monaco binds ⌘B itself). ⌘K stays the
  jump palette. Toggling always writes an explicit choice (the opposite of what's showing), so
  "auto-collapse below 1280px unless the user explicitly expanded it" falls out naturally. Below
  md the shortcut opens/closes the drawer instead.
- **Motion**: `transition-[width]` with `--duration-base` / `--ease-standard`; `motion-reduce:`
  turns it off.
- **Breakpoints** (Tailwind defaults, no custom ones): `sm` 640, `md` 768 (drawer ↔ docked),
  `lg` 1024 (topbar search field ↔ icon; two-pane pages dock their side panel), `xl` 1280
  (auto rail ↔ expanded).
- **Topbar**: `md:hidden` hamburger on the left; the "Search or jump to… ⌘K" field is `lg:flex`,
  below lg it's a 20px search icon opening the same palette. Breadcrumbs (`platform-breadcrumbs.tsx`)
  collapse CSS-only: ≥ lg the design's last three crumbs exactly; sm…lg the first visible crumb folds
  into a "…" antd `Dropdown` listing the whole chain; < sm only the current page. Crumbs truncate
  (`min-w-0`) instead of wrapping.
- **`#platform-main-content`** is still the scroll container; the shell is `h-dvh overflow-hidden`,
  so a page-level horizontal overflow shows up as `main.scrollWidth > main.clientWidth` (check
  that, not just `documentElement.scrollWidth`). Gotcha: an absolutely
  positioned element (e.g. an `sr-only` label) inside a horizontally-scrolling card whose
  containing block is *outside* the card escapes it and widens the whole document — the scroll
  cards are `relative` for that reason.

Page-level responsive conventions (reuse them): `PageContainer`'s header row
wraps (`flex-wrap`, actions can drop below the title); hand-rolled grid tables (`GridTable` in
`features/platform/agents/components/list-primitives.tsx`, API keys, model configs, KB sources, tool
runs) get a `min-w-[…]` and scroll inside an `overflow-x-auto` card (`GridTable` also makes its
first column sticky); `PlatformTable` defaults to antd `scroll={{ x: 'max-content' }}` (desktop
unchanged thanks to antd's `min-width:100%`); underline tab rows scroll below lg
(`max-lg:overflow-x-auto`); detail side panels (audit log, variables) are docked columns ≥ lg and
right-edge slide-overs below, and only auto-select the first row while docked; secondary panels
(KB "Test retrieval", conversation trace/X-Ray inspector) stack under the main pane below lg;
settings' left sub-nav becomes a horizontal tab strip below lg; antd modals are capped at
`calc(100vw - 32px)` and drawers at `100vw` (`globals.css`).

`platform-shell.tsx` (+ `platform-sidebar.tsx`, `platform-header.tsx`, `platform-breadcrumbs.tsx`)
is a from-scratch component, not a fork of anything template-provided. Nav is **dynamic**: the
sidebar reads `orgId`/`projectId`/`envId` via `useParams()` and renders the project- and
environment-scoped groups once the corresponding ids are present (on project-level routes the
env-scoped targets fall back to the project's default environment). Wired into
`src/app/(platform)/layout.tsx`.

## `lobe-antd-provider.tsx`

`PlatformShell` wraps in `LobeAntdProvider` (`EmotionRegistry` + `AntdRegistry` + LobeHub
`ThemeProvider`/`ConfigProvider`, plus the `next-themes` → antd theme-mode bridge). `(platform)` is its only
consumer — still don't assume it's safe to freely restyle without checking
antd/LobeHub components elsewhere in `(platform)` still render correctly; see root
`frontend-next/CLAUDE.md`'s "antd / LobeHub gotchas" section for its known gotchas (the `motion`
instance requirement, `enableGlobalStyle`/`enableCustomFonts` being off) and
`emotion-registry.tsx`'s own header comment for the SSR/hydration fix below.

## Fixed: hydration mismatch on `/(platform)/orgs/**`

Without the fix below, every route under `(platform)/orgs/**` throws a React hydration mismatch in
the browser console on first load. See `emotion-registry.tsx` for the fix itself and full writeup.
Summary:

- **Root cause**: `@lobehub/ui`'s `ThemeProvider` always renders an internal `EssentialStyle`
  component (independent of `enableGlobalStyle`) built on `antd-style`'s `createGlobalStyle`, which
  is literally `@emotion/react`'s `<Global>` component. `Global`'s render is environment-branched by
  design: on the server it returns a real `<style data-emotion="css-global ...">` element inline in
  the tree; on the client it always returns `null` and inserts the rule imperatively via
  `useInsertionEffect` instead. With no cache/extraction wired up for this *separate* ambient
  `@emotion/react` cache (distinct from the `@ant-design/cssinjs` cache `AntdRegistry` already
  handles), that `<style>` tag landed inline in the SSR'd tree — inside antd's `App` component
  (which LobeHub's `ThemeProvider` wraps children in, for its message/notification/modal context) —
  and React's hydration diff failed matching it against the client's `null` in the same spot,
  producing a `<div class="ant-app...">`-vs-`<style data-emotion="css-global ...">`
  mismatch. With the fix reverted, `curl`ing the SSR HTML shows `data-emotion="css-global ..."`
  inline in the response body.
- **Fix**: `emotion-registry.tsx`'s `EmotionRegistry` supplies an explicit `@emotion/react`
  `<CacheProvider>` (via `@emotion/cache`) with `cache.compat = true`, mirroring
  `@ant-design/nextjs-registry`'s `AntdRegistry` pattern but built directly against
  `@emotion/react`/`@emotion/cache` (antd-style has no App Router equivalent of its own —
  `extractStaticStyle` is `renderToString`-only). `compat: true` makes `Global` render `null` on the
  server too, matching the client, while still recording the rule so a `useServerInsertedHTML`
  callback can flush it into `<head>` — with the fix, the same `curl` shows
  `data-emotion="lobe-global ..."` (our registry's cache key) as a single tag injected outside
  the hydrated tree, the same safe pattern `AntdRegistry`'s own inserted `<style id="antd-cssinjs">`
  already uses.
- **Checking it**: with the fix in place there are no "Hydration failed"/mismatch console messages
  on `/orgs/{orgId}`; reverting `EmotionRegistry` and re-checking the raw SSR HTML reproduces the
  inline `<style>` tag.
