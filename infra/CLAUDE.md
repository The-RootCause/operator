# CLAUDE.md — infra

Docker Compose stack: Postgres+pgvector, the Java backend (which is ALSO the identity layer — plain
Spring Security, no IdP container; see "Auth API" below), frontend-next, Gitea. No observability
backend is bundled — see "Observability (OTLP / OpenInference)" below. See root
[CLAUDE.md](../CLAUDE.md) for the `COMPOSE_PROJECT_NAME` worktree-isolation gotcha (don't duplicate
it here — just don't forget it before running `docker compose` from a worktree checkout of this
repo).

## No reverse proxy — every service is directly on its own `localhost:PORT`

There is no gateway or reverse-proxy container; every service is published on its own host port
(see the inventory below).

**frontend-next is the single browser-facing origin for the app and the auth flow.**
`frontend-next/next.config.ts`'s `rewrites()` proxies `/api/v1`, `/bff`, `/auth`, `/oauth2`,
`/login/oauth2`, `/logout`, `/v4`, `/handoff`, `/v3/api-docs`, `/swagger-ui` to the backend
server-side, so the browser only talks to `localhost:23000`. The backend is also published
directly at `localhost:28080` for curl / Swagger UI; both paths reach the same process. Never add a
bare `/login` rewrite: `/login` is the frontend's own page, only `/login/oauth2/:path*` is proxied.

Rules that keep this working:
- **The backend runs with `server.forward-headers-strategy: framework`**
  (`backend/platform-bootstrap/src/main/resources/application.yml`). Next.js's rewrite proxy
  replaces the `Host` header with the destination but sends `X-Forwarded-Host/-Port/-Proto`;
  without the setting, Spring's `{baseUrl}`-based redirects (OAuth2 `redirect_uri`, post-login,
  post-logout) point at the backend's own origin instead of the frontend's.
- **frontend-next listens on 23000 inside the container too** (`23000:23000`, not `23000:3000`):
  the rewrite proxy sends its own listen port as `X-Forwarded-Port`, which ends up in the OAuth2
  `redirect_uri`.
- **`PLATFORM_INTERNAL_ORIGIN` never falls back to `NEXT_PUBLIC_PLATFORM_ORIGIN`.** Frontend and
  backend are always on different ports, so that fallback would point every rewrite back at the
  frontend itself. It defaults to `http://localhost:28080` (`next.config.ts`,
  `src/lib/platform-api/config.ts`); compose sets `http://backend:8080`, and because the standalone
  build bakes the rewrites in, it is a build arg as well as a runtime env var.

**One exception to "the browser talks only to frontend-next": the V4 Socket.IO runtime.** It's a
netty-socketio server inside the backend process on its own port (`28082`; container `8082`,
`PLATFORM_RUNTIME_SOCKET_PORT`; host-run default `28082`). Clients connect with
`io("http://localhost:28082", {path: "/v4/interact/socket"})`. It is deliberately not behind a
`next.config.ts` rewrite, because Next.js rewrites don't proxy WebSocket upgrades reliably, and the
existing `/v4/:path*` rewrite targets the Spring port. CORS on its polling transport echoes the
caller's `Origin` (`PLATFORM_RUNTIME_SOCKET_ALLOWED_ORIGIN` pins it). No cookies are involved: auth
travels in the events. Contract: README "Voiceflow V4 compatible runtime" → Socket.IO.

## Service inventory

| Service | What | Host port(s) | Docker-always or host-dev fast path |
|---|---|---|---|
| `postgres` | `pgvector/pgvector:pg16`, hosts the `platform` database (incl. users/sessions) | `25432` | Docker always (off-the-shelf image) |
| `gitea` | `gitea/gitea:1.22.6`, self-hosted git host — local test target for `GitProviderPort`'s `GITEA` implementation (`backend/platform-gitea-sync`) | `23001→3000` | Docker always |
| `gitea-init` | One-shot idempotent seeding container (same image, shares `gitea`'s data volume) — creates the fixed `platform-bot` admin user + a `test-repo` with placeholder content | n/a (no published port, runs and exits) | Docker always, runs to completion once per `up` |
| `backend` | Spring Boot, built from `backend/platform-bootstrap/Dockerfile` — REST API **and** auth (users, sessions, per-org SSO); also the Voiceflow V4 Socket.IO runtime (`RuntimeSocketServer`, its own Netty listener, path `/v4/interact/socket`) | `28080→8080`, `28082→8082` (Socket.IO) | Has a host-dev fast path: `backend/scripts/dev-run.sh` (see `backend/CLAUDE.md`) |
| `frontend-next` | Next.js — the frontend, single browser-facing origin (see above) | `23000→23000` | Has a host-dev fast path: `cd frontend-next && bun run dev -p 23000` |
| `qdrant`, `weaviate`, `chroma` | Optional vector databases, `integrations` profile only | see "Integrations profile" below | Docker, opt-in |

## Typical fast-dev sequence

Keep the off-the-shelf/config-only pieces up in Docker always — nothing to rebuild for them:

```
docker compose up -d postgres gitea gitea-init
```

Then, for actual backend/frontend-next iteration, stop their containers and run them on the host
instead (skips the Docker image rebuild on every change):

```
docker compose stop backend frontend-next   # only if they were already up
backend/scripts/dev-run.sh                  # backend, on the host JVM, binds localhost:28080
cd frontend-next && bun run dev -p 23000    # frontend-next, on the host, binds localhost:23000
```

Both are reached at the same `localhost:28080`/`localhost:23000` a container would have used —
whichever process is listening on the port wins (a stray host-run process squatting on the port
stops the container from binding it). Sessions live in Postgres (Spring Session JDBC), so a login
carries over between the containerized and host-run backend. For host-dev, set
`PLATFORM_INTERNAL_ORIGIN` in `frontend-next/.env.local` if the backend is not on
`localhost:28080`.

Reach for a full `docker compose up` (with real image rebuilds) only when you actually need to
verify the built artifact itself: final check before considering a change done, or testing the
`Dockerfile`s / production build behavior specifically (e.g. `frontend-next`'s standalone build and
its build-time-baked `PLATFORM_INTERNAL_ORIGIN`, or the backend's actual `bootJar`).

## Secrets — where they really live

- **`infra/.env`** (gitignored, copy of `infra/.env.example`): `POSTGRES_PASSWORD`,
  `GITHUB_APP_ID`, `GITHUB_APP_PRIVATE_KEY_PATH`, `GITHUB_WEBHOOK_SECRET`,
  `GITHUB_TEMPLATE_OWNER`/`GITHUB_TEMPLATE_REPO`, `GITEA_ADMIN_USERNAME`/`GITEA_ADMIN_PASSWORD`,
  `API_KEY_ENCRYPTION_SECRET`, plus the `PLATFORM_*_ALLOW_PRIVATE_*` /
  `OBSERVABILITY_CAPTURE_CONTENT` toggles. Read by
  `docker compose` for `${VAR}` substitution in `docker-compose.yml`, and by
  `backend/scripts/dev-run.sh` for the host-dev path.
- **`infra/observability.env`** (gitignored, OPTIONAL, not shipped): global OTLP exporters
  (`PLATFORM_OBSERVABILITY_EXPORTERS_<n>_*`, may hold vendor API keys in `_HEADERS`). Loaded by the
  `backend` service as `env_file: [{path: ./observability.env, required: false}]` (Compose ≥ 2.24),
  so a missing file is fine. See "Observability" below.
- **`infra/secrets/github-app-key.pem`** (gitignored, OPTIONAL): the GitHub App private key PEM.
  The whole `infra/secrets/` directory (only `.gitkeep` is tracked) is bind-mounted read-only at
  `/run/secrets` in the `backend` container, so the key lands at `/run/secrets/github-app-key.pem`
  (`GITHUB_APP_PRIVATE_KEY_PATH`). This replaced a compose `secrets:` file entry, which made
  `docker compose up` fail when the file didn't exist. With no key (or placeholder `GITHUB_*`
  values), `EnvGitHubAppCredentialsProvider` throws "No platform-wide GitHub App is configured" only
  when a GitHub call needs it, and `GET /orgs/{orgId}/github-app-config` reports
  `platformDefaultConfigured: false` (the settings UI shows "GitHub App not configured").
- **`infra/.env` is generated**, not hand-copied: `infra/scripts/generate-env.sh` (`--force` to
  replace) copies `.env.example` and fills every secret with `openssl rand`; GitHub values stay
  placeholders. `PLATFORM_DEV_SEED_ENABLED` (default `true`) toggles the dev/dev seed.
  `PLATFORM_WEBHOOKS_ALLOW_PRIVATE_TARGETS` and `PLATFORM_KNOWLEDGE_ALLOW_PRIVATE_SOURCES` (both
  default `false`) let webhooks / KB URL sources reach loopback, private-network and Docker-internal
  hosts; cloud metadata stays blocked either way (see `backend/CLAUDE.md` "Outbound URL policy").
- **No identity-provider secrets at all.** Per-org SSO client secrets are entered by org owners in
  the UI and stored AES-GCM-encrypted (`API_KEY_ENCRYPTION_SECRET`) in `org_sso_providers`.
- **GitHub App registration itself** (the App ID, webhook secret, template repo) is created and
  managed by hand on GitHub's side, outside this repo — `.env`'s `GITHUB_*` vars just reference
  values from that external registration.

Never commit `infra/.env` or `infra/secrets/*.pem`; both are gitignored. `infra/.env.example`
ships only placeholder values and is safe to commit.

## Auth API — plain Spring Security, no identity-provider container

**The backend owns identity.** Users (`users`, DelegatingPasswordEncoder/bcrypt hashes), org
membership + roles (`organization_members`: `OWNER|ADMIN|MEMBER`), SSO identity links
(`user_identities`), lockout state (`login_attempts`), per-org SSO providers
(`org_sso_providers`) and sessions (Spring Session JDBC: `SPRING_SESSION*`, Flyway
`V2__spring_session.sql`) all live in the `platform` database. There is no identity-provider
container. Any external IdP — Okta, Entra ID,
Google, Keycloak, authentik, Gitea… — can still be plugged in **per org** as a standard OIDC
provider (SAML: not yet, see below). Code: `platform-api` `com.platform.api.{auth,security}`,
`platform-application` `com.platform.application.identity`.

Login UI = frontend-next `/login` (a Next.js page, NOT proxied). These endpoints are proxied
same-origin by `next.config.ts` (`/auth`, `/bff`, `/oauth2`, `/login/oauth2`, `/logout`). All live on
the session filter chain, are `permitAll`, and every POST is CSRF-protected: send `X-XSRF-TOKEN` =
the `XSRF-TOKEN` cookie (`GET /auth/csrf` primes it). Session cookie: `SESSION` (HttpOnly,
SameSite=Lax, Spring Session defaults), survives backend restarts.

| Endpoint | Request | Responses |
|---|---|---|
| `GET /auth/csrf` | — | `204`, sets `XSRF-TOKEN` cookie |
| `POST /auth/login` | JSON `{"username": "<username or email>", "password": "..."}` (`email` accepted as an alias of `username`) | `200 {"ok": true, "redirect": "/"}` (session id rotated) · `401 {"error": "invalid_credentials", ...}` — wrong password, unknown user, SSO-only user, disabled, **or locked out** (indistinguishable) · `400 {"error": "invalid_request"}` · `409 mfa_required` reserved (never sent) · `403` without body if CSRF missing |
| `POST /auth/logout` | — (CSRF header) | `200 {"redirect": "/login"}` |
| `GET /auth/sso-discovery?email=a@corp.example.com` | — | `{"sso": true, "loginUrl": "/auth/sso/<orgSlug>"}` when an enabled provider's `domains` contains the email domain, else `{"sso": false}` |
| `GET /auth/sso/{orgSlug}` | browser navigation | `302 /oauth2/authorization/org-<slug>-oidc` (Spring: state + nonce + PKCE) → IdP; `302 /login?error=sso_not_configured` if none |
| `GET /bff/session` | — | `200 {"user": {"id": <platform user uuid>, "name", "email"}, "orgs": [slugs], "roles": ["ROLE_ORG_<slug>_<OWNER|ADMIN|MEMBER>"]}` (live from DB) or `401` |

Legacy `GET`/`POST /logout` → ends the session, `302 /login`. Failed SSO callbacks →
`/login?error=sso_failed` (or `access_denied` when the IdP/user cancelled). Unauthenticated API
calls always get `401`, never a redirect.

- **Password login**: `AuthController` → `AuthenticationManager` (`ProviderManager` +
  `DaoAuthenticationProvider` + `PlatformUserDetailsService`), context saved with
  `HttpSessionSecurityContextRepository` after `changeSessionId()`.
- **Lockout**: `LoginAttemptService` listens to `AuthenticationFailureBadCredentialsEvent`; after
  `platform.auth.lockout.max-failures` (5) failures the submitted login key is locked for
  `platform.auth.lockout.duration` (15 min). Same 401 while locked.
- **SSO (OIDC)**: `oauth2Login` over `DbClientRegistrationRepository` (one registration per
  `org_sso_providers` row, built from metadata discovered at SAVE time, cached 60 s, evicted on
  save). Callback `/login/oauth2/code/org-<slug>-oidc` → `PlatformOidcUserService` →
  `SsoProvisioningService` JIT: known (registration, `sub`) → that user; else an existing user
  with the same email is linked **only if** the IdP says `email_verified` and the domain is the
  org's (provider `domains` or `organizations.domain`) — otherwise refused (`sso_failed`); else a
  new SSO-only user; then ensured `MEMBER` of the org.
- **Public/internal split** (`config.backchannelBaseUrl`): if the IdP's public issuer isn't
  reachable from the backend container (local Gitea: issuer `http://localhost:23001/`, backend sees
  `http://gitea:3000`), discovery is fetched via the back-channel origin, `issuer` must still
  match, and token/userinfo/JWKS calls go to the back-channel origin; the browser and `iss`
  validation keep the public URL.
- **SAML**: not implemented (needs `spring-security-saml2-service-provider` + OpenSAML from the
  Shibboleth Maven repo, and `/saml2/**` + `/login/saml2/**` rewrites in `next.config.ts`). A SAML
  `PUT sso-config` is rejected with 400; the GET response still lists the SP values it would use.
- **Dev seed** (`PLATFORM_DEV_SEED_ENABLED=true` in compose): user **`dev` / `dev`**
  (`dev@example.com`, verified) = `OWNER` of org `acme-dev`. Idempotent.

### `GET`/`PUT /api/v1/orgs/{orgId}/sso-config` (OWNER only)

Request (an older shape is still accepted):
```json
{ "providerId": "oidc", "domains": ["acme.com"], "enabled": true,
  "config": { "issuer": "http://localhost:23001/", "clientId": "...", "clientSecret": "...",
              "backchannelBaseUrl": "http://gitea:3000",
              "scopes": "openid profile email",
              "authorizationUrl": "...", "tokenUrl": "...", "userInfoUrl": "...", "jwksUrl": "..." } }
```
Only `issuer` + `clientId` (+ `clientSecret` on first save / when `clientId` changes) are required;
endpoints are discovered. `kind: "OIDC"` is accepted in place of `providerId`. Response:
```json
{ "configured": true, "alias": "org-acme-dev-oidc", "ssoMode": "oidc", "kind": "OIDC",
  "registrationId": "org-acme-dev-oidc", "enabled": true, "issuer": "http://localhost:23001/",
  "clientId": "...", "clientSecretSet": true, "domains": ["acme.com"],
  "endpoints": { "authorizationUri": "...", "tokenUri": "...", "userInfoUri": "...", "jwkSetUri": "..." },
  "backchannelBaseUrl": "http://gitea:3000", "loginUrl": "/auth/sso/acme-dev",
  "serviceProvider": {
    "oidc": { "registrationId": "org-acme-dev-oidc",
              "redirectUri": "http://localhost:23000/login/oauth2/code/org-acme-dev-oidc",
              "scopes": ["openid","profile","email"] },
    "saml": { "registrationId": "org-acme-dev-saml",
              "entityId": "http://localhost:23000/saml2/service-provider-metadata/org-acme-dev-saml",
              "acsUrl": "http://localhost:23000/login/saml2/sso/org-acme-dev-saml",
              "metadataUrl": "http://localhost:23000/saml2/service-provider-metadata/org-acme-dev-saml",
              "supported": false } },
  "updatedAt": "..." }
```
Not configured → `configured:false`, nulls, but `serviceProvider` + `loginUrl` are always filled
(built from `platform.public-base-url`, `PLATFORM_PUBLIC_BASE_URL`, default `http://localhost:23000`).

### Org authorization (enforced)

`OrgAccessInterceptor` (every `/api/v1/**` handler) resolves the org from path variables `orgId`,
`projectId`, `envId`, `kbId`, `conflictId`, and `id` under `/api/v1/conversations/` — unknown id,
mixed orgs, or non-member → **404**. Body-scoped endpoints check explicitly
(`POST /api/v1/tools/test-run`'s `environmentId`/`conversationId`; `POST
/api/v1/model-configs/test-connection`'s `apiKeyId`). Roles via `@PreAuthorize("@orgAccess.atLeast(...)")`
(→ **403**): **ADMIN** for project create, environment create, merge + conflict resolve, traffic
split create/update/delete, webhook create/update/delete, model-config create/update/delete, org
API keys (all), runtime API keys (all), GitHub-app-config PUT, org PATCH; **OWNER** for sso-config
(GET + PUT). Everything else org-scoped needs MEMBER. `GET /api/v1/orgs` lists only member orgs;
`POST /api/v1/orgs` is open to any signed-in user (creator = OWNER); `POST /orgs/auto-join` joins
an org whose `domain` matches only for a verified or SSO-sourced email. Unscoped:
`/api/v1/providers`, `/api/v1/model-capabilities`, `/api/v1/rerankers/catalog/**`. The `vectorDatabaseId` and `rerankerId`
path variables resolve to their org too. Vector databases and rerankers follow the contract's rule: MEMBER reads, ADMIN tests and
writes (`POST …/vector-databases/test`, `POST …/rerankers/test`, POST/PUT/DELETE). State-variable
suggestions (`/api/v1/environments/{envId}/state-variables/suggestions`): MEMBER reads, ADMIN for
`…/{key}/declare` and `…/{key}/dismiss`. `/webhooks/**` (HMAC) is unchanged.

### Runtime-API-key routes (`SecurityConfig`'s `@Order(0)` chain)

`securityMatcher("/state/user/**", "/state/transcript/**", "/v4/**")` — stateless (`SessionCreationPolicy.STATELESS`,
no `SESSION` cookie read or created), CSRF disabled, two filters that each pick their own paths:
`RuntimeApiKeyAuthenticationFilter` (`Authorization: <raw rtk_live_… key>`, no Bearer;
missing/unknown/revoked → the same 401 JSON) for everything except the session-scoped V4 routes and
`/v4/files/**`; `RuntimeSessionAuthenticationFilter` (`Authorization: <vf_sess_… sessionKey>`) for
`/v4/interact/**` and `/v4/sessions/upload` (missing/malformed → 401, a project key there → 401
"needs a sessionKey", unknown/expired/ended → 404).
- `POST /state/user/{userId}/interact` — Voiceflow-compatible interact.
- `GET /state/transcript/{transcriptId}`, `PUT /state/transcript/{transcriptId}`,
  `DELETE /state/transcript/{transcriptId}`, `PATCH /state/transcript/{transcriptId}/variables` —
  a conversation's `state.*` (transcriptId = conversation id). The key is project-scoped
  (`RuntimeApiKeyPrincipal.projectId`): another project's conversation, an unknown id and a
  malformed id are all 404. Writes are actor `runtime:<keyPrefix>`. See `backend/CLAUDE.md`
  "Runtime transcript state API".
- **Voiceflow V4** (see `backend/CLAUDE.md` "V4 session runtime", `docs/voiceflow-v4-compat.md`):
  - project key: `POST /v4/sessions/{projectID}/environments/{environmentID}` (env UUID or alias)
    and `POST /v4/sessions/{projectID}` (traffic split) → `{sessionKey, transcriptID, versionID}`;
    path project ≠ key project → 404.
  - sessionKey: `POST /v4/interact` (`{traces:[…]}`), `POST /v4/interact/stream` (SSE),
    `POST /v4/interact/upload` = `POST /v4/sessions/upload` (multipart `file`).
  - public: `GET /v4/files/{token}/{filename}` (256-bit token; images/PDF inline, else attachment,
    `nosniff`, HTML/SVG never accepted). Files live in the `runtime-uploads` volume
    (`/data/runtime-uploads`, `PLATFORM_RUNTIME_UPLOADS_DIR`); URLs are built from
    `PLATFORM_PUBLIC_BASE_URL`, and frontend-next proxies `/v4/**` so they work on :23000.
  - Socket.IO: `/v4/interact/socket` is **not** on this Spring port and not in this chain. It's
    `RuntimeSocketServer`'s own Netty listener on `28082` (see "No reverse proxy" above). Auth is
    per event: a `sessionKey` to resume, a runtime key (`client.start.authorization`) to create.

### Git push webhooks (`GitWebhookSecurityConfig`, `@Order(-9)`)

`securityMatcher("/webhooks/**")`: stateless, CSRF off, `permitAll`; each controller verifies the
delivery itself. `POST /webhooks/github` (`X-Hub-Signature-256`), `POST /webhooks/gitea`
(`X-Gitea-Signature` = hex HMAC-SHA256 of the body, event `X-Gitea-Event: push`) and
`POST /webhooks/gitlab` (`X-Gitlab-Token`, event `X-Gitlab-Event: Push Hook`); bad/missing secret →
401, other events → 200 ignored. Gitea/GitLab hooks are auto-registered on project create at
`PLATFORM_GIT_WEBHOOK_BASE_URL` + `/webhooks/<provider>` (compose: `http://backend:8080`; host-run
default `http://host.docker.internal:28080`; blank disables), with a per-project secret
(`projects.git_webhook_secret`, AES-GCM); existing projects' hooks are re-ensured at backend
startup (`PLATFORM_GIT_WEBHOOK_REGISTER_ON_STARTUP`, default `true`) and on demand by an admin
(`POST /api/v1/projects/{projectId}/git-webhook`). Compose sets Gitea's
`GITEA__webhook__ALLOWED_HOST_LIST=external,private,loopback` so it may deliver to the backend.
Optional platform-wide secrets for hand-made hooks: `GITEA_WEBHOOK_SECRET`, `GITLAB_WEBHOOK_SECRET`.

### Human-handoff webhook (`HandoffWebhookSecurityConfig`, `@Order(-10)`)

`securityMatcher("/handoff/webhook/**")`: stateless, CSRF off, `permitAll` at the filter level.
`HandoffInboundWebhookService` authenticates each call against the handoff integrations of the
body's `projectId`, using `Authorization: Bearer <inbound secret>` or Voiceflow's
`X-Signature`/`X-Signature-Timestamp` HMAC. frontend-next proxies `/handoff/:path*` too. Base URLs on
loopback or a private network (for example `host.docker.internal`) need
`PLATFORM_HANDOFF_ALLOW_PRIVATE_TARGETS=true` in `infra/.env`. See `backend/CLAUDE.md` "Human
handoff".

**Not done**: MFA, self-service signup, password reset/change, user/member management API (add
members/roles other than via SSO JIT, auto-join, org creation, dev seed), SAML.

## Integrations profile — local vector databases (Qdrant, Weaviate, Chroma)

Optional test targets for the pluggable vector databases (`docs/integrations-contract.md` §3), behind
the `integrations` compose profile so a plain `docker compose up` never starts them. Starting them
touches no other container:

```
docker compose --profile integrations up -d qdrant weaviate chroma
```

| Service | Image | Host ports | From the backend container | Notes |
|---|---|---|---|---|
| `qdrant` | `qdrant/qdrant:v1.17.1` (matches the `io.qdrant:client` 1.17.0 LangChain4j pulls in) | `26333` REST + dashboard, `26334` gRPC | `http://qdrant:6334` | The Qdrant Java client is gRPC-only, so connections use the 6334 port |
| `weaviate` | `semitechnologies/weaviate:1.32.0` | `28081` REST, `25051` gRPC | `http://weaviate:8080` | Anonymous access (local only), no vectorizer module |
| `chroma` | `chromadb/chroma:1.5.9` | `28000` | `http://chroma:8000` | v2 API |

Data lives in the `qdrant-data` / `weaviate-data` / `chroma-data` volumes. No API keys are needed
locally (leave `credentialRef` empty). `docker compose --profile integrations stop qdrant weaviate chroma`
stops them again.

## Gitea — local self-hosted git provider test target

`gitea` + `gitea-init` (`infra/docker-compose.yml`) exist purely so the provider-agnostic
`GitProviderPort` write path (branch, commit, PR) is exercisable end to end — with a real git
hosting API, real HTTP calls, no mocks — without any real GitHub/GitLab account or network access.
See `backend/platform-gitea-sync/CLAUDE.md` for the `GiteaProviderAdapter` implementation itself
and the real Gitea API-shape gotchas discovered building it.

- **Image/persistence**: `gitea/gitea:1.22.6`, using its built-in sqlite3 support (not the shared
  `postgres` instance — this is a throwaway local test fixture, a second real DB dependency would
  be pure overhead) on a dedicated named volume (`gitea-data:/data`) so seeded state survives
  `docker compose down`/`up` (not `down -v`).
- **Install-wizard bypass**: `GITEA__security__INSTALL_LOCK=true` plus
  `GITEA__database__DB_TYPE=sqlite3`, `GITEA__server__DOMAIN`/`ROOT_URL` pinned to `localhost:23001`
  (its own published port, so clone URLs and API `html_url` fields are correct for a host-run
  backend and a human browsing the repo), SSH disabled, registration disabled (only the seeded bot
  account should exist), and `GITEA__webhook__ALLOWED_HOST_LIST=external,private,loopback` so push
  webhooks can reach the backend. All via the `GITEA__<section>__<key>` env-var-to-`app.ini`
  convention, applied on every container start.
- **Health check**: `GET /api/healthz` (outside `/api/v1`); curl is present in this image.
- **Host port `23001`** (`23001→3000`) for a host-run backend or a browser; container-to-container
  traffic (the `backend` service, `GiteaProviderAdapter`'s `baseUrl`, `GITEA_BASE_URL`) uses
  `http://gitea:3000`.
- **Seeding (`gitea-init` + `infra/gitea/seed.sh`)**: a separate one-shot container, same image,
  sharing `gitea`'s own data volume — the standard "CLI sidecar over a shared volume" idiom for
  auto-provisioning a Gitea admin (there's no HTTP API to create the very first admin user).
  `gitea admin user create` runs via `su-exec git ...` (the image's own `/usr/bin/entrypoint`
  reconciles the `git` user's uid/gid first; running as any other uid against an
  already-initialized volume can't open the sqlite DB file). Creates:
  - Admin/bot user `platform-bot` (`GITEA_ADMIN_USERNAME`/`GITEA_ADMIN_PASSWORD` in `infra/.env`)
    — fixed credentials on purpose, since Gitea's token-issuing API mints a random value that
    can't be pinned to a seed-script constant.
  - Repo `platform-bot/test-repo` (`auto_init: true`, default branch `main`) with seeded
    `agents/.gitkeep` and `tools/.gitkeep` placeholders alongside the auto-generated `README.md`.
  - Every step checks "does this already exist" first (plain HTTP status checks — the image has
    no `jq`), so re-running on every `docker compose up` never fails.
- **Live test**: `backend/platform-gitea-sync`'s `GiteaProviderAdapterLiveIT` (gated on
  `GITEA_LIVE_TEST=true`) runs `createBranch` → `commitFileToBranch` → `openChangeRequest` against
  a running Gitea. Use a distinct compose project name for a throwaway stack
  (`docker compose -p platform-gitea-verify up -d gitea gitea-init`, then `down -v`).

## Observability (OTLP / OpenInference)

The stack bundles no trace backend. The backend exports OpenTelemetry spans with OpenInference attributes to any OTLP backend (Phoenix, Arize AX,
Braintrust, an external Langfuse, Honeycomb, Datadog, a collector):

- **Global exporters**: `PLATFORM_OBSERVABILITY_EXPORTERS_<n>_{NAME,PRESET,ENDPOINT,PROTOCOL,HEADERS,ENABLED,CAPTURECONTENT,TIMEOUT}`
  in `infra/observability.env` (see "Secrets" above and the commented example in `.env.example`).
- **Per-project destinations**: project → Observability page (own sidebar entry) → catalog →
  full-page wizard (`projects/<id>/observability/connect/<preset>`; test-before-save; stored in Postgres).
  Their endpoints obey `PLATFORM_OBSERVABILITY_ALLOW_PRIVATE_TARGETS` (default `false`: loopback,
  RFC 1918 and Docker service names refused; cloud metadata always refused). To send to a trace
  backend running as a container/host process on this machine, set it to `true` in `infra/.env`.
- **`OBSERVABILITY_CAPTURE_CONTENT`** (default `true`): `false` exports metadata + token counts only.
- Nothing configured → tracing is a no-op (no errors, nothing sampled).
- frontend-next's trace links: `NEXT_PUBLIC_TRACES_URL_TEMPLATE` (build arg + env, default empty =
  hidden).

Full contract (properties, presets, span shape, API): SETUP.md "Observability (OpenTelemetry /
OpenInference)" and `backend/CLAUDE.md`'s LangChain4j "Observability" paragraph.

## Live verification (Spring Security auth)

Fresh volumes (`docker compose down -v --remove-orphans && docker compose up -d --build`): all
services healthy, `DevOrgSeeder` created `dev` + `acme-dev`. Then
(Playwright fresh contexts on `http://localhost:23000`, plus curl against `:28080`):
- `/` → `/login`; `dev`/wrong → inline "Invalid username or password."; `dev`/`dev` → `/orgs/<id>`.
  `/bff/session` = `orgs:["acme-dev"]`, `roles:["ROLE_ORG_acme-dev_OWNER"]`, `user.id` = platform
  uuid. Cookies: `SESSION` HttpOnly SameSite=Lax, `XSRF-TOKEN` readable.
- `docker restart platform-backend-1` → same browser/curl session still 200 (Spring Session JDBC).
- Logout → `{redirect:"/login"}`, then `/bff/session` 401.
- Lockout: 5 bad passwords for `mia` → the correct password also gets the same 401;
  `login_attempts` shows `locked_until` +15 min (unknown logins are throttled the same way).
- Authz: outsider `bob` → `GET /api/v1/orgs` = `[]`, `GET /orgs/{acme}` and `/projects` = 404;
  member `mia` → org 200, `api-keys` 403, `sso-config` 403, project create 403.
- SSO, Gitea as upstream IdP: Gitea OAuth2 app (redirect `http://localhost:23000/login/oauth2/code/org-acme-dev-oidc`)
  saved through the Settings → Single sign-on view (issuer `http://localhost:23001/`, internal IdP URL
  `http://gitea:3000`); discovery for `alice@example.local` → `sso:true`. Chain:
  `302 /auth/sso/acme-dev → 302 /oauth2/authorization/org-acme-dev-oidc → 303 gitea /login/oauth/authorize
  → (gitea login + grant) → 302 /login/oauth2/code/org-acme-dev-oidc → / → /orgs/<id>`. New Gitea user
  `sso-alice` was JIT-created (SSO-only, `user_identities` row) as `MEMBER` of acme-dev.
- `/actuator/health` 200; `/state/user/{id}/interact` with a bogus key → its own 401.
- Audit rows carry the platform user id as `actor_id`.
- Long-running services have `restart: unless-stopped`: image builds on a ~8 GB Docker VM can
  OOM-kill a container (exit 137); it comes back by itself.
