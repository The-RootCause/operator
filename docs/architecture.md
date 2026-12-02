# Architecture

An open, inspectable, self-hostable alternative to Voiceflow for building AI agents: agents with
instructions, model selection, tools, knowledge bases, functions and a subagent hierarchy with
fine-grained access control. Two Voiceflow weaknesses drive the design: no visibility into what
happens at runtime (answered by OpenTelemetry traces and a per-conversation timeline), and a
UI-only proprietary store (answered by git-backed definitions).

This page is the overview. Contracts for individual features live next to it in `docs/`; runbooks
are in [SETUP.md](../SETUP.md) and the `CLAUDE.md` files.

## Stack

- **Monorepo**: `backend/` (Java 21, Spring Boot, LangChain4j, multi-module Gradle),
  `frontend-next/` (Next.js, React, TypeScript, shadcn/ui, Tailwind, TanStack Query), `infra/`
  (Docker Compose).
- **Data**: PostgreSQL 16 with pgvector — platform metadata, users and sessions, the runtime index of
  definitions, conversations and traces, and the built-in vector store. External vector databases
  are optional.
- **Identity**: plain Spring Security inside the backend; no identity-provider container.
- **Git hosts**: GitHub (GitHub App), Gitea, GitLab — or none (gitless projects).
- **Observability**: OTLP export with OpenInference attributes to any backend; none is bundled.

## 1. Domain model: definitions in git, Postgres as index

Hierarchy: organization → project → environment. Each environment holds agents, tools, functions,
skills, knowledge bases, variables, webhooks and conversations.

Definitions are one file per entity (YAML, or `SKILL.md` for skills), each carrying a **stable
`id` independent of filename/slug** (the semantic merge relies on it):
- `agents/<slug>/agent.yaml` — instructions, model ref, tool/KB/subagent relations (slug-keyed
  maps), runtime options.
- `tools/<slug>/tool.yaml` — JSON Schema params, description, implementation binding (HTTP,
  JavaScript sandbox, MCP server, Java bean, LangChain4j built-in).
- `functions/<slug>/function.yaml` — deterministic step pipelines run on transcripts
  ([functions.md](./functions.md)).
- `knowledge/<slug>/kb.yaml` — sources (git file, URL, uploaded file), chunking/embedding and
  retrieval settings.
- `skills/<slug>/SKILL.md` (+ `references/*.md`) — instruction packs agents load on demand
  ([skills.md](./skills.md)).

**Git-backed projects**: the project is a real repository; every environment is a real branch;
every UI edit becomes a commit (open environments) or a branch + pull/merge request (protected
environments). Edits made directly in the repository arrive through push webhooks and are synced
into Postgres. **Gitless projects** have no git host: the platform keeps a virtual repository
per environment (the same files, in Postgres, behind the same `GitProviderPort`), so writes,
version tokens, fork, diff and merge share one code path with git ([gitless.md](./gitless.md)).
Having no pull requests, a protected gitless environment refuses UI edits (409
`ENVIRONMENT_PROTECTED`) and changes only by merging another environment into it.

### Definition types

Every git-tracked definition type is one entry in a registry: the pure half
(`platform-syncintegration` `DefinitionKind`/`DefinitionKinds`: layout, parse, canonical document,
ref fields, secret lint) and the persistence half (`platform-application`
`DefinitionType`/`DefinitionTypeRegistry`: index upsert/delete, version lines, row ids by path).
Fork, diff and merge need no per-type hook: they work on the files and their canonical documents.
Sync (git push, resync and the gitless virtual repository), the gitless diff/merge engine, conflict lookups, the V4
`versionID` and `GET /api/v1/definition-types` (which drives the frontend merge view) iterate it in
this order:

| Key | Snapshot type | Files | References (by slug) |
|---|---|---|---|
| `stateVariables` | `STATE_VARIABLES` | `state/variables.yaml` (one per environment) | — |
| `variables` | `VARIABLES` | `variables.yaml` (one per environment; schema only, never values) | — |
| `tool` | `TOOL` | `tools/<slug>/tool.yaml` | environment variables / secrets in bindings |
| `knowledgeBase` | `KNOWLEDGE_BASE` | `knowledge/<slug>/kb.yaml` | `embedding_model`, `vector_database`, `retrieval.reranker`, `retrieval.llm_rerank_model` |
| `function` | `FUNCTION` | `functions/<slug>/function.yaml` | step `modelConfig`, step tools |
| `skill` | `SKILL` | `skills/<slug>/SKILL.md` + `skills/<slug>/references/*.md` | `allowed-tools` (tool slugs) |
| `agent` | `AGENT` | `agents/<slug>/agent.yaml` | `model`, `tools`, `knowledge_bases`, `subagents`, `runtime.skills` |
| `project` | `PROJECT` | `project.yaml` (one per environment) | `main_agent` |

Agents come after the types their relations reference, and `project.yaml` (whose `main_agent`
names an agent) comes last. The three environment-level files are described in
[environment-declarations.md](./environment-declarations.md): an absent file means "not declared"
(the database state stays), a present one is the whole declaration. Model configs, vector
databases and rerankers are project-scoped connections referenced by slug.

Postgres is the queryable runtime index, never the source of truth for definitions. Each
git-backed row carries `source_commit_sha` and `sync_status (CLEAN, DIRTY, CONFLICT)` plus the
parsed spec. Postgres-only data: identity and org membership, encrypted API keys, hashed runtime
API keys, model/vector-database/reranker connections, conversations, messages, execution traces,
conversation state, environment variable values (their schema is `variables.yaml`), audit log, sync conflicts, webhook deliveries, function
runs, and the grant/link tables (`agent_tool_grants`, `agent_subagent_edges`,
`agent_knowledge_base_links`).

## 2. Backend

Modules (`backend/`):
- `platform-domain` — framework-free core types.
- `platform-persistence` — JPA entities, repositories, Flyway migrations.
- `platform-application` — use cases: chat execution, authorization, git change proposals,
  environment fork/merge (git and gitless), knowledge ingestion/retrieval, functions, human handoff,
  the Voiceflow-compatible runtime, connections, audit.
- `platform-langchain4j` — LLM integration: per-turn agent assembly, chat/embedding model
  factories, tool executors, retrieval pipeline, vector-store and reranker adapters, tracing.
- `platform-syncintegration` — the provider-neutral sync layer: the seam between the backend and
  the git providers (including `GitProviderPort`) plus the engine every provider shares — parsing,
  serialization, semantic diff, `GitWriteService` and the push-webhook path. `GitWriteService`
  compares the edited file's current blob sha with the one the UI loaded (stale edits are rejected,
  not overwritten) before writing.
- `platform-github-sync`, `platform-gitea-sync`, `platform-gitlab-sync` — one adapter per git host
  (GitHub also: App auth, repo provisioning, its webhook endpoint, the atomic no-PR merge).
- `platform-api` — REST controllers (`/api/v1/**`), SSE chat streaming, security chains, OpenAPI
  (`/v3/api-docs`, `/swagger-ui.html`, `/docs`).
- `platform-bootstrap` — the Spring Boot application.

Package map (by concern; details in each module's `CLAUDE.md`):

| Module | Package | Holds |
|---|---|---|
| `platform-application` | `agent` | agent reads, graph, reachability; tool grants, subagent edges, KB links |
| | `environment` | environment create/fork/main agent, deletion, protection, variables, state-variable declarations |
| | `org`, `project` | organizations (+ per-org GitHub App config), projects |
| | `apikey`, `audit`, `knowledge`, `tool`, `traffic` | API keys, audit log, knowledge bases, tools, traffic splits |
| | `conversation` / `chat` | conversation list, timeline and tool-call history / turn execution |
| | `gitwrite`, `gitless`, `merge`, `sync` | UI edit → git, the platform-versioned store, merge, inbound sync + conflicts |
| | `gitprovider` (`gitprovider.github`) | provider-neutral git-host wiring and webhook ports (GitHub-only beans) |
| `platform-syncintegration` | `com.platform.sync` (`.definition`, `.git`) | ports, `Parsed*` DTOs, definition registry, `GitProviderPort` |
| | `.parsing`, `.serialize`, `.diff` | YAML/`SKILL.md` parsing, YAML serialization, semantic diff |
| | `.write`, `.webhook` | `GitWriteService`; `BranchSyncCoordinator`, Gitea/GitLab webhook endpoint |
| `platform-github-sync` | `com.platform.githubsync.*` | GitHub App auth, adapter, provisioning, GitHub webhook, atomic merge |

A read-only service keeps the `*QueryService` name; one that also writes is a `*Service`.

Runtime of one chat turn:
- `AgentAssembler` builds a LangChain4j `AiServices` instance per agent per turn from the Postgres
  index (model, granted tools, retriever, memory) — never touching git on the hot path.
- Tools run behind `ToolAccessGuard` (`agent_tool_grants`). Subagent edges are either `DELEGATE`
  (the child runs inside the parent's turn as a tool call; output can be redacted with
  `can_read_output = false`) or `TRANSFER` (the child becomes the conversation's active agent)
  ([agent-routing.md](./agent-routing.md)).
- Knowledge retrieval: vector or hybrid (vector + keyword, RRF) search per KB, optional reranking,
  relevance floors ([retrieval.md](./retrieval.md)); vectors live in pgvector or a project's vector
  database connection ([integrations-contract.md](./integrations-contract.md)).
- Model access goes through project-scoped model connections with per-environment credentials,
  retries and fallback; prompt caching is opt-in ([prompt-caching.md](./prompt-caching.md)).
- Variables: `input`, `state` (per conversation), `vars` (per environment, secrets encrypted) and
  computed `system.*` with a replayable clock ([system-variables.md](./system-variables.md)).
- Skills are loaded on demand by agents that opt in (`runtime.skills`, [skills.md](./skills.md));
  opt-in reply checks verify the final reply before it is sent (`runtime.guardrails`,
  [reply-guardrails.md](./reply-guardrails.md)).
- Human handoff to an external service pauses the AI while a human agent answers.
- Functions run on transcript lifecycle events, synchronously on `conversation.started` /
  `turn.started`, or manually ([functions.md](./functions.md)).

Runtime APIs for end-user clients, authenticated with project runtime API keys: the Voiceflow V3
`POST /state/user/{userId}/interact`, the transcript state API, and a Voiceflow V4-compatible
session runtime over HTTP, SSE and Socket.IO ([voiceflow-v4-compat.md](./voiceflow-v4-compat.md)).

### Merge engine

Environment-to-environment merges combine a git-level merge with a semantic diff keyed by the
entities' stable `id`, catching rename-vs-rename and delete-vs-edit conflicts a text merge misses.
Two conflict signals are kept apart: **`STALE_BASE`** (the edited file changed since it was loaded —
refresh) and **`GIT_MERGE_CONFLICT`/`SEMANTIC_CONFLICT`** (a branch merge can't auto-resolve).
Conflicts land in `sync_conflicts` and are resolved in the app or in the git host's PR UI. Gitless
projects use the same model on canonical documents (field-level 3-way merge). In a protected environment a change proposed as a pull
request leaves the served row untouched (only a `pendingPrUrl` marker) until the merge syncs it; a
fork copies secret variables without their values (`needsValue`).

### Audit

Every mutating service writes `audit_log` rows with the organization id resolved from the
environment. Changes arriving by push are recorded with the git origin and joined by correlation id
to the row written when the edit was proposed.

## 3. Frontend

`frontend-next/` is the only frontend: Next.js App Router, shadcn/ui, TanStack Query for server
state. Routes are nested as `/orgs/[orgId]/projects/[projectId]/env/[envId]/…` (agents, tools,
functions, skills, knowledge bases, conversations, tool calls, variables, webhooks, merge), plus project
pages (models, integrations, observability) and org settings. API types are generated from the
backend's OpenAPI spec (`bun run api:sync` / `api:check`).

Editors resend the `source_commit_sha` they loaded; a mismatch surfaces a "changed since you
loaded it" state instead of overwriting. The merge screen shows an add/modify/delete diff with
one-click merge, or a conflict panel when the merge can't auto-resolve.

## 4. Auth

The backend owns identity: `users` (password hashes), `organization_members`
(`OWNER|ADMIN|MEMBER`), `user_identities` (SSO links), `login_attempts` (lockout),
`org_sso_providers`. The frontend's own `/login` page calls `POST /auth/login`; sessions are Spring
Session JDBC (survive restarts, no Redis). The browser never holds a token: the backend acts as the
BFF with an HttpOnly session cookie, and CSRF is a double-submit cookie.

Per-org SSO is one OIDC client registration per org, stored in the database and configured by the
org owner in the UI; any OIDC IdP works. First federated login provisions the user just in time.
SAML is not implemented.

Authorization: a central interceptor resolves the org from `/api/v1` path variables and returns 404
to non-members; admin operations need `ADMIN`, SSO config `OWNER` (403 otherwise). Runtime API
traffic (`/state/**`, `/v4/**`) and git/handoff webhooks run on separate stateless filter chains.
Full contract: [infra/CLAUDE.md](../infra/CLAUDE.md) "Auth API".

## 5. Infra

`infra/docker-compose.yml`: `postgres` (pgvector), `backend`, `frontend-next`, `gitea` +
`gitea-init` (a local git host with a seeded repo), and optional `qdrant`/`weaviate`/`chroma`
behind the `integrations` profile. No reverse proxy: every service has its own host port, and
frontend-next's `rewrites()` proxy the API and auth routes so the browser sees a single origin.
Ports and setup: [SETUP.md](../SETUP.md).

GitHub App credentials (private key, webhook secret, app id) are loaded from the environment and an
optional mounted key file, separately from the tenant-scoped encrypted `api_keys` table.

## 6. Observability

The backend emits OpenTelemetry spans with OpenInference attributes: one trace per chat turn
(`AGENT` → `LLM` / `TOOL` / nested `AGENT` / `RETRIEVER` → `RERANKER` / `EMBEDDING`), plus spans
for function runs and handoffs. Spans go over OTLP to global exporters and/or per-project
destinations configured in the UI (Phoenix, Arize, Braintrust, Langfuse, Honeycomb, Datadog, any
collector). Content capture can be turned off; secrets are redacted at export time. Inside the app,
every conversation has a timeline of messages, tool calls, retrievals, state writes and handoffs.
