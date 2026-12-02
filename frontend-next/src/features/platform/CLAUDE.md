# CLAUDE.md — `src/features/platform/`

Feature modules backing the real platform domain UI at `src/app/(platform)/orgs/[orgId]/**` (see
that directory's `CLAUDE.md` for the route tree and stub-vs-real status), each with its own
`features/platform/<name>/` module: `orgs`, `projects`, `environments`, `agents`
(+ `agents/subagents`), `tools`, `knowledge-bases`, `model-configs`, `merge`, `api-keys`,
`sso-config`, `audit-log`, `github-app-config` — no `NotMigrated` stubs remain. Each area's own
header comments name the exact backend endpoints it calls. Patterns vary slightly area-to-area —
the two flagged below
(`tools`, `knowledge-bases`) are genuinely different patterns worth knowing before assuming every
area looks like `orgs`/`projects`.

Deterministic flows are Functions (`functions/`); on-demand instructions are Skills (`skills/`).

**Modals, not drawers**: every scoped create/edit surface under `features/platform/**` is an antd
`Modal`, not a side `Drawer` (e.g.
`state-variables/components/state-variable-drawer.tsx`, `environment-variables/components/
environment-variable-drawer.tsx`, `environments/components/create-environment-drawer.tsx`,
`traffic-splits/components/traffic-splits-view.tsx`'s inline rule editor, `projects/components/
create-project-drawer.tsx`, `agents/components/agent-form.tsx`'s chat panel, `api-keys/components/
create-api-key-drawer.tsx`, `knowledge-bases/components/kb-test-query-drawer.tsx`, `model-configs/
components/model-config-editor-drawer.tsx`, `webhooks/components/create-webhook-drawer.tsx`), sized
for its content to keep the design consistent, in three tiers, not ten one-off widths: `width={480}` for a simple ≤5-field
form, `width={600}` for a denser form or one with an inline result/status panel
(`model-config-editor-drawer.tsx`), `width={720}` for the two chat-/turn-history-shaped cases that
need real vertical room (`agent-form.tsx`'s chat modal, `kb-test-query-drawer.tsx`'s retrieval-test
panel) with an explicit `height`/`overflow` set on the Modal's `styles.body` so the existing internal
scroll region (message list / turn history) keeps working inside a Modal instead of a Drawer's
naturally-full-viewport height. Several of these files keep a `*-drawer.tsx` filename and
internal names (`state-variable-drawer.tsx`, `useStateVariableDrawer`, `create-api-key-drawer.tsx`,
etc.) from when they were drawers; don't assume a `*-drawer.tsx` filename means an actual antd
`Drawer` is inside it. Don't introduce a `Drawer` for new work in this tree.

`tools/` is the area to check for two patterns not yet needed by `orgs`/`projects`:

- **A git-backed change-proposal write** (`api/service.ts`'s `createTool`/`saveTool`) — the OpenAPI
  snapshot only documents a bare `200` success shape for these because springdoc can't see past the
  sealed `ChangeProposalResult` the real Java code returns (200 direct-commit / 202 pull-request /
  409 stale-base — see `backend/platform-api/.../ChangeProposalResponses.java`); the real response
  shape and the `isStaleBaseError` runtime guard are hand-authored from that Java source directly
  in `tools/api/service.ts`, not from generated types. Any future area with a `.../changes` PUT
  endpoint (agents) will need the same treatment.
- **A full-page editor instead of a Modal** (`tools/components/tool-editor-view.tsx` + its sections in `tool-editor/`, at its own
  `tools/[toolId]` route) — used instead of this codebase's usual antd `Modal` pattern (see "Modals,
  not drawers" above) because the editor has a JSON Schema textarea plus the stale-base conflict flow
  above, and the route is already scaffolded as its own page rather than a modal over the list.

`knowledge-bases/` now has full CRUD (backend gained `POST`/`PUT .../changes`/`DELETE` for the KB
definition — same git-backed-change-proposal shape as `tools/`, see that bullet above — plus real
`kb_sources` CRUD at `POST`/`PUT`/`DELETE /api/v1/knowledge-bases/{kbId}/sources[/{id}]`, which is
now also git-backed: kb.yaml `sources:` is written first; a protected environment answers 202 with
no body and the row only appears after the PR merges — see docs/retrieval.md "Sources in kb.yaml,
and uploaded files"; the service functions return `KbSourceView | undefined`). If these write endpoints are missing from the checked-in
OpenAPI snapshot, `api/service.ts` hand-authors them the same way
`tools/api/service.ts` already does for its own git-backed writes — cast `platformApi.POST`/`PUT`/
`DELETE` through `as any` per that file's header comment, not derived from generated types. `bun run api:sync` picks these up for real. Its list page still uses antd `Table`'s `expandable.expandedRowRender` (not a separate
page) to show each KB's sources on expand — ported from the old page's per-card expand toggle, now
extended to be editable (add/edit/remove a source) rather than read-only. Create/edit for the KB
itself is an antd `Modal` (`components/knowledge-base-settings-modal.tsx`). `kb-test-query-drawer.tsx`
(same directory, filename kept despite not containing a `Drawer` — see "Modals, not drawers" above) is a genuinely different
thing — an environment-wide retrieval-testing chat-like tool, not KB create/edit.

`agents/subagents/` is another area with a route shape worth knowing before assuming every list
page is "just a table": the list (`subagents/page.tsx` → `components/subagents-view.tsx`) doesn't
expand rows inline, because an inline expansion couldn't hold real depth. The list stays a plain table
(name/slug + the three permission `Switch` columns, toggled inline) and clicking a row/"Open"
navigates to a real, separate full-page detail route,
`subagents/[childAgentId]/page.tsx` → `components/subagent-detail-view.tsx`, one level under the
list (`.../agents/[agentId]/subagents/[childAgentId]`). That detail page holds: the child agent's
instructions (read-only, with a deep link to the real editor at `.../agents/[childAgentId]`), the
relocated delegation-conditions editor, a per-tool tool-access table (each row's "Details" action
opens a wide (`width={960}`) `Modal` with the description-override input and per-parameter
binding-source pickers — progressive disclosure, not everything inline in the list), and a
read-only list of the child's own nested subagents. `agents/api/queries.ts`'s
`agentToolGrantsQueryOptions`/`agentToolGrantCandidatesQueryOptions` now return the richer
`ToolGrantSummary` shape (`descriptionOverride`/`jsonSchema`/`paramBindings`, see
`src/types/platform.ts`), and `replaceAgentToolGrants`/`useReplaceAgentToolGrants` take
`ToolGrantWriteRequest[]` (`{toolId, constraints}`) instead of a bare `toolIds: string[]` — the real
`ReplaceToolGrantsRequest`/`ToolGrantRequest` shape. Per-parameter bindings are a 5-value UPPERCASE
enum with per-source lookup-key field names — `{source: 'AGENT'}` (no-op) | `{source: 'STATE',
stateKey, fallback?}` (three-tier: bound state value → `fallback` literal → the LLM's own argument)
| `{source: 'GLOBAL'|'SECRET', varKey}` (same `environment_variables` lookup either way — `SECRET`
is purely a semantically-distinct label, filtered to `isSecret: true` entries in the picker) |
`{source: 'CALLER', key}` (unchanged field name — see `ToolGrantParamBinding` in
`src/types/platform.ts` for the full doc comment). The source of truth is
`ParamBindingToolExecutor` in `platform-langchain4j` (plus its unit tests); this shape
**superseded an earlier lowercase/single-`key` shape**, so re-check that Java source before
trusting a contract claim here. The `features/platform/
state-variables/` module (read-only `getStateVariables`/`stateVariablesQueryOptions`, mirroring
`environment-variables/api/service.ts`'s hand-authored-endpoint treatment) backs the "State
variable" binding option's key picker (`AutoComplete`, still free-text-capable); the
picker degrades to plain free text if `GET .../state-variables` 404s/500s, so it isn't a hard
dependency. The endpoint has full CRUD — see the `environment-variables` note below;
`state-variables/api/service.ts` also exports `createStateVariable`/
`updateStateVariable`/`deleteStateVariable`, so if this area's own management UI (rather than just
this picker) is ever touched, use those instead of hand-rolling new fetch calls.

`environment-variables/` now manages **two** declarative registries on one page, not one:
`components/environment-variables-view.tsx` renders the pre-existing `vars` section (unchanged)
plus a second `state.* — declared state variables` section backed by
`features/platform/state-variables/` (`api/{service,queries,mutations}.ts`,
`components/{state-variable-drawer,state-variables-table}.tsx` — a Modal-over-`Table` pattern
despite the filename, same as the `vars` section, its own `schemas/state-variable.ts` with a free-text JSON-literal
`defaultValueText` field parsed at submit time). Backend: `state_variable_declarations` table,
`StateVariableController`/`StateVariableService` mirroring `EnvironmentVariableController`/
`-QueryService` field-for-field — full contract in `backend/CLAUDE.md`'s "Domain model" section and
`platform-langchain4j/CLAUDE.md`'s "Variable system" section. Also wired into the tool editor's
`{{`-triggered autocomplete (`tools/components/variable-autocomplete.ts`'s `buildVariableSuggestions`
now takes an optional `stateVariables` param, sourced the same way `environmentVariables` already
was) and into `variable-reference-helper.tsx`'s click-based popover — both now list real declared
`state.*` keys (with description as a hint) alongside the pre-existing free-text "type your own key"
fallback, since a JavaScript tool can still `state.set` an undeclared key at runtime. A declared
default appears in the `{{`-autocomplete's `state.*` group and is seeded into a new conversation's
`conversation_state` row by `POST .../conversations` (via `ChatExecutionService.startConversation`).

`github-app-config/` is the org-admin settings area for self-hoster-configurable per-org GitHub App
credentials (App ID / private key PEM / webhook secret), falling back to the platform-wide
env-var-configured App when unset. Backend endpoint (`GET/PUT /api/v1/orgs/{orgId}/github-app-config`)
isn't in the checked-in OpenAPI snapshot yet — same
`as any`-cast-`platformApi.GET`/`PUT` treatment `knowledge-bases/api/service.ts` gives its own
not-yet-generated endpoints. `GithubAppConfigSummary`/`SaveGithubAppConfigInput` are hand-authored
directly in `github-app-config/api/service.ts` (not `types/platform.ts`) since neither is derived
from a generated schema — same treatment `tools/api/service.ts` gives `ToolChangeResult`. `GET`
never returns real secret material, only `hasPrivateKey`/`hasWebhookSecret` booleans, and is always
**200**: an org with no config row gets `configured: false` (`id`/`appId`/timestamps null), not a 404. The view's
`configured`/`isReconfigure` read `config.configured`. "Use your own app" is behind `RoleGate`
(ADMIN+, since the PUT is). The PUT DTO's
`privateKeyPem`/`webhookSecret` are optional on a reconfigure ("leave the stored value unchanged",
same discipline `EnvironmentVariableController`'s `is_secret` fields already use) but **both** are
required together on first-time create — `webhookSecret` is NOT optional-forever;
`GitHubAppConfigService.upsert` throws `IllegalArgumentException` for a
blank one when no row exists yet, and `schemas/github-app-config.ts`'s Zod schema mirrors that
exactly. The view (`components/github-app-config-view.tsx`) follows `sso-config`'s
status-card-then-form UX, but the form itself is an antd `Modal` (`destroyOnHidden`) rather than an
inline card — a 3-field bounded/scoped edit, using progressive disclosure (same shape as the other
areas' Modals, see "Modals, not drawers" above). `appId` (not secret) pre-fills on reconfigure; the private key
and webhook secret fields never do — the modal always opens with those two blank. **`destroyOnHidden`
alone does NOT provide this**, despite looking like it should: it only unmounts the `Modal`'s portal
content, not `GithubAppConfigModal` itself (which stays mounted the whole time, `open` just toggles
visibility), so `useAppForm`'s internal field state — including a just-typed real secret — would silently
survive a close/reopen and reappear pre-filled next time "Reconfigure" was opened.
It's handled the same way `sso-config-view.tsx` actually gets its guarantee: a `modalKey` state bumped in
`openModal()` and passed as `GithubAppConfigModal`'s React `key`, forcing a genuine remount (fresh
`useAppForm` instance) on every open — `destroyOnHidden` is still there for the visual
open/close transition, but the privacy guarantee comes from the key-bump, not from it.

## Use the typed client, not `apiFetch<T>()`

Everything in `features/platform/**` calls the backend through `platformApi`
(`@/lib/platform-api/typed-client`), **not** the older untyped `apiFetch<T>()` in
`@/lib/platform-api/client.ts`. This is a real, deliberate difference from the rest of the app:

- `apiFetch<T>()` remains for older call sites (e.g. `features/chat`'s SSE chat) that predate the
  typed client — don't use it for anything new under `features/platform/`.
- `platformApi` is an `openapi-fetch` client (`src/lib/platform-api/typed-client.ts`) generated
  against `src/types/generated/platform-api.d.ts`, which is codegen'd by `bun run api:codegen`
  (`openapi-typescript openapi/platform.json -o src/types/generated/platform-api.d.ts`) from the
  checked-in snapshot `frontend-next/openapi/platform.json` — a real capture of the Java backend's
  `/v3/api-docs`. Request paths, path/query params, and response bodies are type-checked against
  the actual backend contract at compile time, not hand-typed.
- It carries the same CSRF-header-echo (`X-XSRF-TOKEN`) and 401-event behavior as `client.ts`, via
  an `openapi-fetch` middleware. `baseUrl` is **conditional**, not always `''`: relative (same-origin,
  proxied by `next.config.ts`'s `rewrites()`) in the browser, but `INTERNAL_ORIGIN` (absolute) when
  this module is evaluated server-side — with a relative URL every area's SSR pass would throw
  `Failed to parse URL from /api/v1/...` and silently fall back to full client rendering
  (self-healing, but skipping SSR and logging an error on every platform page). See
  `typed-client.ts`'s comments for the full mechanism (module-init-time `typeof window` check, plus
  a `serverCookieMiddleware` forwarding the incoming request's cookies since a server-side `fetch`
  has no browser cookie jar).
- Domain types consumed by feature code live in `src/types/platform.ts`, which re-shapes the raw
  generated `components['schemas']` into friendlier non-optional types (springdoc marks every
  field optional; `Full<T>` narrows the ones the backend always populates). Read that file before
  adding a new type — it documents which fields are hand-authored (e.g. merge/change-proposal
  responses, which springdoc can only describe as opaque `object`) versus derived from the spec.
- Regenerating the snapshot: `bun run api:sync` (exports the spec from the backend via
  `OpenApiSnapshotExportIT`, no compose, then runs `api:codegen`); `bun run api:check` fails on drift.

The typed client already caught two real bugs versus hand-written types: `Project.orgId` doesn't
exist on the real API — it's `organizationId`; `Environment.protected` doesn't exist — it's
`isProtected`. Always cross-check against `src/types/platform.ts` and the generated schema.

## The `api/{service.ts,queries.ts,mutations.ts}` pattern

Each area is a 2-or-3-file API layer, e.g. `orgs/api/{service.ts,queries.ts}` and `projects/api/
{service.ts,queries.ts,mutations.ts}`:

- **`service.ts`** — plain async functions calling `platformApi.GET/POST/...`, one function per
  backend endpoint, typed return values from `src/types/platform.ts`. Header comment names the exact
  backend endpoints it calls.
- **`queries.ts`** — a `<name>Keys` key factory (`all`/`list`/`detail(id)`) plus `queryOptions(...)`
  wrappers (`@tanstack/react-query`) per read, e.g. `organizationsQueryOptions()`,
  `organizationQueryOptions(orgId)`. Server components `void prefetchQuery()` these; client
  components `useSuspenseQuery`/`useQuery` them — same convention as the rest of the app (see root
  `frontend-next/CLAUDE.md`'s "Critical Conventions").
- **`mutations.ts`** (only where a write exists — `projects` has `useCreateProject`, `orgs` doesn't
  yet) — `useMutation` hooks that call a `service.ts` function and invalidate the relevant
  `queryKeys` on success.
- **`components/`** sits alongside `api/` in each area (e.g. `orgs/components/org-overview-view.tsx`,
  `projects/components/{projects-list-view,create-project-drawer}.tsx`) and a `schemas/` folder
  holds Zod schemas for forms (`projects/schemas/project.ts`).

To add a new area: read the backend controller/DTO first, then replicate this exact file layout —
don't invent a different shape per area.
