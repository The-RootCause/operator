# CLAUDE.md — frontend-next

The platform's web UI: Next.js 16 (App Router), React 19, Tailwind v4, antd 6 via LobeHub UI for
most domain pages, shadcn/ui primitives for the rest. Started from an MIT dashboard starter
(credit and `LICENSE` kept); every template demo page has since been removed. Usage, scripts and
licensing: [README.md](./README.md).

## Where things are

- `src/app/login/` — the sign-in page (posts to the backend's `/auth/*`, not proxied pages).
- `src/app/(platform)/orgs/[orgId]/**` — the whole product UI: org settings → projects
  (`models`, `integrations`, `observability`) → `env/[envId]/` (agents, tools, functions,
  skills, knowledge-bases, conversations, tool-calls, variables, webhooks, merge). Per-route notes:
  [src/app/(platform)/CLAUDE.md](./src/app/(platform)/CLAUDE.md).
- `src/features/platform/<area>/` — one module per area (`api/service.ts` → `api/queries.ts` /
  `api/mutations.ts`, `components/`, `lib/`, `schemas/`). Conventions and the two API clients:
  [src/features/platform/CLAUDE.md](./src/features/platform/CLAUDE.md).
- `src/features/chat/` — the live SSE playground chat used inside the platform pages.
- `src/components/layout/` — `PlatformShell` (sidebar, header, breadcrumbs) and
  `LobeAntdProvider`: [src/components/layout/CLAUDE.md](./src/components/layout/CLAUDE.md).
- `src/components/ui/` — shadcn primitives (only the ones in use are kept; add new ones with the
  shadcn CLI when needed). `src/components/forms/` — TanStack Form field components
  ([docs/forms.md](./docs/forms.md)).
- `src/lib/platform-api/` — `apiFetch` (CSRF echo, 401 event), the typed `platformApi`
  (openapi-fetch), `serverApiFetch` for Server Components, session helpers.
- `src/types/platform.ts` — domain types aliased from the generated
  `src/types/generated/platform-api.d.ts` schemas (made non-optional, nullability and string enums
  narrowed); hand-written only where the spec is opaque (JSON columns, sealed results, error bodies).

## Rules

- **Read the backend controller/DTO first** (`backend/platform-api/src/main/java/com/platform/api/controller/`).
  Never guess shapes: `Agent.modelConfigId` is a UUID, never an embedded object; `Tool` has no
  `name`, only `slug`. Create (`POST .../agents`) and edit (`PUT .../agents/{id}/changes`, with
  `baseCommitSha` for stale-base checks) are different endpoints. `POST
  /api/v1/model-configs/test-connection` is always `200`, the result is in the body.
- **OpenAPI types**: after changing a backend controller/DTO run `bun run api:sync` (regenerates
  `openapi/platform.json` and the generated types from the backend, no compose); `bun run
  api:check` fails when they drift.
- **Icons** only from `@/components/icons` (`Icons.*`, `<Icon name='…' />`): **Lucide**
  (`lucide-react`, pinned, ISC) stroke icons. `src/components/icons/glyph-map.ts` is the static,
  typed map from glyph name (the old Material Symbols names, kept so `GlyphName` and call sites
  stay stable) to a named Lucide import — to add one, import it there and add a row (never a
  dynamic/barrel lookup, never `lucide-react` imported elsewhere). Weight is the `--icon-stroke`
  token (1.5) in screen px at every size (non-scaling stroke ≈ `absoluteStrokeWidth`), so don't
  pass `strokeWidth`; size via `size` / `--icon-size*`. Brand/model/service marks are a separate
  system (`brands*.ts(x)`, `bun run icons:brands`). No other icon library.
- **Theme**: `src/styles/theme.css` is the single source of every visual value (see below). No
  hex/rgb colors, px radii, font-family strings, ad-hoc shadows or inline color styles anywhere
  else in `src/`.
- **Responsive**: every page must work at phone width.
- **Data fetching**: React Query (`useSuspenseQuery` + key factories, `useMutation` for writes);
  `nuqs` for URL state.
- **Forms**: `useAppForm` from `@/lib/form` + `form.AppField` with the field components in
  `@/components/forms/fields`; form-level Zod validators.
- **Page headers**: `PageContainer` props (`pageTitle`, `pageDescription`, `pageHeaderAction`).
- **Formatting**: single quotes (JSX too), no trailing comma, 2-space indent (`bun run format`).
- **Checks before done**: `bunx tsc --noEmit`, `bun run lint` (0 errors), `bun test`.

## Theme — `src/styles/theme.css`

Written the standard Tailwind v4 / shadcn way: `:root { … }` holds every raw token (shadcn names
plus surface/ink tiers, brand, status, inverse, elevation, typography, layout, motion), `.dark`
overrides the same variables, `@theme inline` maps them to utilities (`bg-surface-subtle`,
`text-ink-4`, `text-success-text`, `shadow-pop`, `w-sidebar`, …), and `@theme static` derives every
radius from `--radius`. Use the semantic radii: `rounded-mark` 3 · `-tag` 4 · `-badge` 5 · `-nav` 6
· `-button` 7 · `-input` 8 · `-tile` 10 · `-avatar` 11 · `-card` 12 · `-dialog` 14. Icon sizes:
`--icon-size` (18) and `--icon-size-xs|sm|md|lg|xl` (14/16/17/20/22); icon stroke `--icon-stroke` (1.5px).

`globals.css` only imports Tailwind + `theme.css` and holds element defaults and antd overrides
(all `var(--…)`). antd/LobeHub read the same variables at runtime (`lobe-antd-provider.tsx` builds
the antd theme from computed CSS variables and re-reads them on `.dark` toggles), so one edit in
`theme.css` restyles Tailwind, shadcn and antd. antd CSS lives in `@layer antd`, below Tailwind
utilities. Deliberate exceptions to the no-literal rule: `color-field.tsx`'s `#000000` placeholder,
data-table cell renderers that tint a caller-supplied color, and `features/platform/sso-config/**`.

## antd / LobeHub gotchas

- `@ant-design/nextjs-registry`'s `AntdRegistry` (in `LobeAntdProvider`, wrapped by
  `(platform)/layout.tsx`) extracts antd's SSR styles; LobeHub's separate emotion cache goes
  through `EmotionRegistry` (`compat: true`), without which every page hydrates with a mismatch
  (see `src/components/layout/CLAUDE.md`).
- LobeHub `ThemeProvider` runs with `enableGlobalStyle` and `enableCustomFonts` **off** — on, they
  inject a document-wide body reset and CDN fonts that fight Tailwind.
- LobeHub's `ConfigProvider` must receive `motion={m}` (from `motion/react-m`) or its buttons throw
  at render time — `next build` does not catch it because every route is dynamic. Boot the app and
  hit a page before calling a provider change done.

## Backend, proxying and auth

The browser talks only to this app's origin. `next.config.ts` `rewrites()` proxy `/api/v1`,
`/bff`, `/auth`, `/oauth2`, `/login/oauth2`, `/logout`, `/v3/api-docs`, `/swagger-ui`, `/v4`,
`/handoff` to the backend (`PLATFORM_INTERNAL_ORIGIN`: `http://backend:8080` in compose,
`http://localhost:28080` on the host; it never falls back to `NEXT_PUBLIC_PLATFORM_ORIGIN`). In a
standalone build the rewrite target is baked in at build time, so it must be a Docker build arg as
well as a runtime env var.

Auth is the backend's `SESSION` cookie (Spring Security + Spring Session JDBC); this app never
sees a token. `/login` posts `POST /auth/login`; SSO goes `/auth/sso-discovery` →
`/auth/sso/{orgSlug}`; `getServerSession()` (`lib/platform-api/session.ts`) reads `GET
/bff/session` and redirects to `/login` on `null`; sign-out is `POST /auth/logout`. Every mutating
request needs `X-XSRF-TOKEN` echoing the `XSRF-TOKEN` cookie — `apiFetch` already does it. Server
Components must call `serverApiFetch` (forwards cookies), never a `'use client'` service function.
Full contract: `infra/CLAUDE.md` "Auth API".

## Environment variables

- `NEXT_PUBLIC_PLATFORM_ORIGIN` — browser-facing origin (default `http://localhost:23000`).
- `PLATFORM_INTERNAL_ORIGIN` — where the server-side proxy reaches the backend (see above).
- `NEXT_PUBLIC_TRACES_URL_TEMPLATE` — optional deep link into a trace viewer (`{traceId}`,
  `{conversationId}`, `{sessionId}`); built by `features/platform/conversations/lib/traces-url.ts`,
  hidden when unset. Build arg *and* runtime env.

`env.example.txt` is the host-dev template (copy to `.env.local`).
