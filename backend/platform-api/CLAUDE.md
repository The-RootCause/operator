# CLAUDE.md — platform-api

REST controllers (`/api/v1/**`), the SSE chat-streaming endpoint, the auth API
(`/auth/**`, plain Spring Security — contract in `infra/CLAUDE.md` "Auth API"), and the security
config (session chain with password login + per-org OIDC `oauth2Login`, method security, org access). See [backend/CLAUDE.md](../CLAUDE.md)'s module graph and its "No global
exception handler existed for a long time" / CSRF gotchas — both live in this module and are
cross-referenced, not repeated, below.

## Dependency rules

Depends only on `platform-domain` + `platform-application` — **never** `platform-persistence` or
`platform-github-sync` directly (the root-documented rule this module exists to keep controllers
thin and enforce). If a controller needs a persistence-layer enum/type, it isn't available here by
design; add the conversion in `platform-application` instead.

## Package layout

- **`controller/`** — one `@RestController` per resource (`AgentController`, `ToolController`,
  `KnowledgeBaseController`, `DefinitionTypeController`, `ModelConfigController`, `ProjectController`,
  `EnvironmentController`, `EnvironmentVariableController`, `StateVariableController`,
  `OrganizationController`, `ApiKeyController`, `RuntimeApiKeyController`, `AuditLogController`,
  `ConversationController`, `VoiceflowCompatConversationController`, `MergeController`,
  `SsoConfigController`, `SubagentController`, `ToolTestRunController`), plus
  `ChangeProposalResponses` (shared response-shaping for the propose-change endpoints).
  `EnvironmentVariableController` (`/api/v1/environments/{envId}/variables`, full CRUD),
  `StateVariableController` (`/api/v1/environments/{envId}/state-variables`, full CRUD — the
  declarative `state_variable_declarations` registry, distinct from the runtime `conversation_state`
  store; see `platform-langchain4j/CLAUDE.md`'s "Variable system" section), and
  `ToolTestRunController` (`POST /api/v1/tools/test-run`) back the tool variable system — see
  `platform-langchain4j/CLAUDE.md`'s "Variable system"/"Tool test-run" sections for the full design.
  `RuntimeApiKeyController` (`/api/v1/projects/{projectId}/runtime-api-keys`) issues/revokes the
  one-way-hashed credentials that `VoiceflowCompatConversationController`
  (`POST /state/user/{userId}/interact`, top-level, outside `/api/v1`) authenticates against — see
  root `backend/CLAUDE.md`'s "Voiceflow-compatible interact endpoint" / "Runtime API keys" sections
  for the full design; only the wiring specific to this module is repeated below.
- **`bff/`** — `BffSessionController`, the session-introspection endpoint the frontend's
  `fetch('/bff/session')` probe hits (see `SecurityConfig`'s javadoc for how that probe interacts
  with the login redirect).
- **`auth/`** — `AuthController` (`/auth/login`, `/auth/logout`, `/auth/sso-discovery`,
  `/auth/sso/{orgSlug}`, `/auth/csrf`) — password login through the `AuthenticationManager` bean,
  lockout check first — and `LoginFailedException`.
- **`security/`** — `SecurityConfig` (two ordered `SecurityFilterChain` beans — see below — plus
  the password `AuthenticationManager` and the PKCE authorization-request resolver),
  `RuntimeApiKeyAuthenticationFilter`, `PlatformOidcUserService` (oauth2Login user loader → SSO JIT
  provisioning), `OrgAccess` (`@orgAccess` SpEL bean) + `OrgAccessInterceptor` +
  `OrgAccessWebConfig` (org membership 404 / role 403 — see `infra/CLAUDE.md` "Org authorization"),
  `OrgNotFoundException`, `CsrfCookieFilter`.
- **`web/`** — `GlobalExceptionHandler` (root-documented: `IllegalArgumentException`→400,
  `NoSuchElementException`→404, everything else a generic logged 500 — keep using those two
  exception types for intentional user-facing errors in new controllers), `AuthenticatedPrincipals`,
  and `ApiReferenceController` (`GET /docs` — Scalar's API reference UI over `/v3/api-docs`).

## Conventions specific to this module

- **Two `SecurityFilterChain` beans.** `@Order(0)`'s `runtimeApiKeyFilterChain` is matched by
  path (`/state/user/**` only) and authenticates via `RuntimeApiKeyAuthenticationFilter` against
  `runtime_api_keys` (one-way-hashed secret, no `Bearer` scheme prefix — see root CLAUDE.md).
  Everything else — SPA-via-cookie, webhooks with their own HMAC auth — is `@Order(1)`'s session
  chain. There is no Bearer-JWT resource-server chain (nothing issues such tokens;
  `spring-boot-starter-oauth2-resource-server` is not a dependency).
- **Org access**: membership is automatic for any `/api/v1` handler using the standard path
  variables; admin/owner-only handlers need `@PreAuthorize("@orgAccess.atLeast('ADMIN')")` (or
  `'OWNER'`). `AccessDeniedException` → 403 JSON in `GlobalExceptionHandler` (it would otherwise
  hit the catch-all 500).
  Read `SecurityConfig`'s class javadoc before touching any chain; it documents a real
  end-to-end-testing history (PKCE `code_challenge_method` failures, post-login redirect landing on a
  stale cached `/bff/session` 401 probe, the CSRF handler mismatch) behind each non-obvious line.
- `/v3/api-docs/**`, `/swagger-ui/**`, `/swagger-ui.html`, `/docs`, `/docs/**` are `permitAll()` in
  the session chain — springdoc-generated OpenAPI JSON/UI plus the Scalar reference page built on
  top of it, all read-only API-shape metadata, added for frontend-next's codegen pipeline and for
  external integrators reading the API surface (see this module's `build.gradle.kts` comment for the
  springdoc version/Spring Boot compatibility rationale).
- **404s: throw `NotFound.of("Agent", id)` (`web/NotFound`), never return
  `ResponseEntity.notFound().build()`** — that sends an empty body, bypassing the standard
  `{errorCode, message}` JSON. `ControllerNotFoundBodyTest` fails the build if one creeps back in.
- New controllers should throw `IllegalArgumentException`/`NoSuchElementException` for
  intentional error cases rather than returning a manually-built error `ResponseEntity` —
  `GlobalExceptionHandler` already maps both to the right status code, and any raw exception
  message that isn't a wrapped `IllegalArgumentException`/`NoSuchElementException` gets flattened to
  a generic 500 body specifically so internals (e.g. a wrapped `GitHubSyncException`) never leak to
  the client.
