# CLAUDE.md — monorepo root

Open-source, self-hostable AI agent platform (a Voiceflow alternative). Git-primary domain model:
a project can be backed by a real git repo (GitHub App, Gitea or GitLab, all behind
`GitProviderPort`) where every environment is a real branch and every UI edit becomes a real commit
or PR; without a repo, projects are *gitless* and the platform versions them itself (same fork/merge
model). Postgres is a queryable runtime index, never the source of truth for
agent/tool/knowledge-base/function/skill definitions (the definition types are one registry; see
docs/architecture.md "Definition types"). Full architecture/design rationale:
**[docs/architecture.md](./docs/architecture.md)**; per-feature docs live next to it in
[docs/](./docs).

**Users start at [README.md](./README.md) and [SETUP.md](./SETUP.md)** (install via
`infra/scripts/generate-env.sh` + `docker compose up -d --build`, ports, Ollama, optional
integrations, troubleshooting). Verification history and the open backlog: [docs/QUALITY.md](./docs/QUALITY.md).
The GitHub App is optional: the stack starts without `infra/secrets/github-app-key.pem`.

## Layout

- **`backend/`** — Java 21, Spring Boot, multi-module Gradle (versions in
  `backend/gradle/libs.versions.toml`). REST API at `/api/v1/**`, Voiceflow-compatible runtime at
  `/state/**` and `/v4/**`, git push webhooks at `/webhooks/{github,gitea,gitlab}`. Git providers
  are separate modules: `platform-github-sync`, `platform-gitea-sync`, `platform-gitlab-sync`. See
  [backend/CLAUDE.md](./backend/CLAUDE.md).
- **`frontend-next/`** — THE frontend: Next.js + React + TypeScript + shadcn/ui, based on an
  MIT-licensed starter (credit and license in `frontend-next/README.md` / `LICENSE`). Published directly at `localhost:23000`. See [frontend-next/CLAUDE.md](./frontend-next/CLAUDE.md)
  (incl. the "Platform Integration" section and `bun run api:sync` / `api:check` for the OpenAPI
  types). Route tree under `src/app/(platform)/orgs/[orgId]/`: `settings`, and
  `projects/[projectId]/` with `models`, `integrations`, `observability` and `env/[envId]/`
  (`agents`, `tools`, `functions`, `skills`, `knowledge-bases`, `conversations`, `tool-calls`,
  `variables`, `webhooks`, `merge`). Per-route notes:
  [frontend-next/src/app/(platform)/CLAUDE.md](./frontend-next/src/app/\(platform\)/CLAUDE.md). When
  in doubt about what a feature should do, read the backend controller/DTO.
- **`infra/`** — Docker Compose (host ports in the 2xxxx range; full map in SETUP.md): Postgres +
  pgvector, the backend (which is also the identity layer: plain Spring Security owns users,
  sessions, org roles and per-org OIDC SSO; there is no IdP container), frontend-next, Gitea, and
  optional vector databases behind the `integrations` profile. No observability backend is bundled:
  the backend exports OTLP traces with OpenInference attributes to whatever is configured. No reverse
  proxy: every service is on its own `localhost:PORT`. See [infra/CLAUDE.md](./infra/CLAUDE.md).

## Working practices

- **Use subagents (the `Agent` tool) for anything beyond a small, single-file change.** Spawn
  parallel subagents for independent chunks of work (e.g. one on a backend feature, another on a
  frontend/UI migration) rather than doing everything serially in the main thread — this keeps the
  main conversation's context/token usage from ballooning on work whose intermediate steps don't
  need to stay in context. Reserve direct edits in the main thread for genuinely small, targeted
  changes or work that depends on context already built up in this conversation.
- **Only properly licensed upstream code.** frontend-next's base template was chosen because it is
  genuinely MIT (verified from its `LICENSE` file); an earlier candidate was rejected for having no
  license at all. Don't vendor unlicensed templates or code.

## Cross-cutting gotchas

- **`platform-api` must never depend on `platform-persistence` or any `platform-*-sync` module directly**
  — persistence-layer enums/types get converted to Strings/DTOs at the `platform-application` layer
  first. Enforced by the Gradle module graph; violating it won't compile.
- Every mutating backend service that writes an audit-log row **must resolve `organization_id`
  from the environment before calling `AuditService.record(...)`** — it's a NOT NULL column, and
  passing `null` 500s on first real use. The fix is
  always "look up `EnvironmentEntity.projectId` → `ProjectEntity.organizationId`".
- Frontend DTOs must match the *real* backend response shape, not guessed/mocked shapes — e.g.
  `Agent.modelConfigId` (a UUID) is what the API actually returns, never an embedded
  `{provider, modelName}` object; `Tool` has no `name` field at all, only `slug`. When adding a new
  page against a real endpoint, read the actual Java controller/DTO in `backend/platform-api` first.
- **Never run `docker compose` from a git worktree without setting `COMPOSE_PROJECT_NAME` first**
  (`export COMPOSE_PROJECT_NAME=platform-<something>`). `infra/docker-compose.yml`'s project/network
  names default to plain `platform`/`platform-net`; without the override, a worktree's stack
  silently attaches to and recreates whatever's already running under that name — including a live
  main-checkout dev stack (e.g. restarting its Postgres container).
