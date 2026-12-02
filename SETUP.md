# Setup

This guide takes you from a fresh clone to a running platform with a local LLM, then covers the
optional pieces (vector databases, SSO, GitHub), host development, tests and troubleshooting.

## 1. Prerequisites

- **Docker Desktop** (or Docker Engine + Compose v2, **2.24 or newer**) with **at least 8 GB of
  memory** assigned to Docker (Docker Desktop → Settings → Resources). Image builds (Gradle,
  Next.js) are the memory peak: if a build dies with exit code 137, give Docker a bit more. Every
  long-running service has `restart: unless-stopped`.
- **openssl** and **bash** (to generate secrets; both ship with macOS and Linux).
- **Ollama** (optional, recommended): a local LLM so you don't need any cloud API key.
  https://ollama.com/download
- For host development only: **Java 21**, **Bun** (1.2+) and **Node.js 22**.

## 2. Install

```bash
git clone <this repository> agent-platform
cd agent-platform
infra/scripts/generate-env.sh
cd infra
docker compose up -d --build
```

`generate-env.sh` copies `infra/.env.example` to `infra/.env` and fills every secret (database,
Gitea, the AES key that encrypts stored API keys) with fresh
random values from `openssl rand`. It refuses to overwrite an existing `infra/.env`; pass `--force`
to regenerate. Regenerating doesn't change passwords already stored in Docker volumes, so after
`--force` also run `docker compose down -v` (this deletes all data).

The first build takes several minutes: the backend is a full Gradle build inside Docker. Watch
progress with:

```bash
docker compose ps          # every service should reach "healthy" (gitea-init exits 0)
docker compose logs -f backend
```

## 3. Services and ports

`infra/docker-compose.yml` starts `postgres`, `backend`, `frontend-next`, `gitea` and `gitea-init`
(a one-shot container that seeds Gitea's `platform-bot` user and a `test-repo`, then exits). The
`integrations` profile adds optional `qdrant`, `weaviate` and `chroma` (section 6). No
identity-provider, reverse-proxy or observability container is part of the stack.

Every service is published directly on `localhost`. Ports live in the 2xxxx range so the stack can
run next to other local services.

| Port | Service | Notes |
|---|---|---|
| **23000** | frontend-next | **The app.** Open http://localhost:23000 |
| 28080 | backend | REST API, `/actuator/health`, Swagger UI at `/swagger-ui.html`, API reference at `/docs` |
| 28082 | backend | Voiceflow V4 Socket.IO runtime (`/v4/interact/socket`) |
| 23001 | Gitea | Bundled git server (`platform-bot` / `GITEA_ADMIN_PASSWORD` from `infra/.env`) |
| 25432 | Postgres + pgvector | user `platform`, password `POSTGRES_PASSWORD` from `infra/.env` |
| 26333 / 26334 | Qdrant REST + dashboard / gRPC | `integrations` profile only |
| 28081 / 25051 | Weaviate REST / gRPC | `integrations` profile only |
| 28000 | Chroma | `integrations` profile only |

## 4. First login

Open http://localhost:23000 and sign in as **`dev` / `dev`**. This user (`dev@example.com`, owner of
the org `acme-dev`) is created by the backend's dev seed on first boot.

**Before exposing the platform to anyone else**, deal with the seed. Self-service sign-up and a
password-change screen don't exist yet, so the seed is how the first owner gets in:

1. Sign in as `dev`, create your organization, and either configure SSO for it (section 7) or keep
   using the `dev` account as its owner.
2. Replace the well-known password. With the stack running:
   ```bash
   docker compose exec postgres psql -U platform -d platform -c \
     "CREATE EXTENSION IF NOT EXISTS pgcrypto;
      UPDATE users SET password_hash = '{bcrypt}' || crypt('a-long-new-password', gen_salt('bf', 10))
      WHERE username = 'dev';"
   ```
   Or disable the account once SSO works: `UPDATE users SET enabled = false WHERE username = 'dev';`
3. Set `PLATFORM_DEV_SEED_ENABLED=false` in `infra/.env` and run `docker compose up -d backend`, so
   the seed never recreates the account.

Failed logins lock an account: 5 wrong passwords lock that login for 15 minutes (see
Troubleshooting).

## 5. Connect a real LLM (Ollama)

1. Install Ollama and pull a small chat model plus an embedding model:
   ```bash
   ollama pull qwen2.5:3b
   ollama pull nomic-embed-text
   ```
   `qwen2.5:3b` supports tool calling and runs on a laptop CPU. Any larger tool-capable model works
   the same way.
2. In the app, open (or create) a project. Model connections belong to a project.
3. Go to **Models & data → Language models → Ollama**.
4. **Credentials:** base URL `http://host.docker.internal:11434`, no API key. The backend runs in
   Docker, so `localhost` would point at the backend container itself. Click verify.
5. **Models:** the wizard lists the models Ollama has pulled. Enable `qwen2.5:3b` and set it as the
   **default for agents**; enable `nomic-embed-text:latest` and set it as the **default for
   knowledge**.
6. **Test:** run the draft test. It sends a prompt through your environment's main agent with its
   real tools and checks key access, streaming, tool calls and embedding dimensions.
7. **Environments:** keep it enabled for `main` and save.

Agents without a model of their own (including the environment's main agent, which project
creation sets up before any model exists) now use `qwen2.5:3b`, and new knowledge bases embed with
`nomic-embed-text`. Try it: create an HTTP tool, create an agent, grant it the tool in the agent's
tool settings, and ask it something in the chat console that needs the tool. The console shows the
tool call and its result as they happen.

The same wizard handles OpenAI, Anthropic, Azure OpenAI, Bedrock, Vertex AI, Gemini, Mistral,
Hugging Face, watsonx and OpenAI-compatible endpoints. Their API keys are stored as encrypted
environment secrets (`secrets.KEY`). Prompt caching can be turned on per connection
([docs/prompt-caching.md](docs/prompt-caching.md)).

To call your agents from your own app, create a runtime API key on the project's **Integrations**
page and use the Voiceflow-compatible runtime API (README "Voiceflow V4 compatible runtime").

## 6. Optional: local vector databases

The built-in pgvector store needs nothing extra. To try external vector databases, start the
`integrations` profile:

```bash
docker compose --profile integrations up -d qdrant weaviate chroma
```

Then add them under **Models & data → Vector databases**, using the URLs the backend container sees:

| Database | URL to enter | Browse from the host |
|---|---|---|
| Qdrant | `http://qdrant:6334` (gRPC; the Java client is gRPC-only) | http://localhost:26333/dashboard |
| Weaviate | `http://weaviate:8080` | http://localhost:28081 |
| Chroma | `http://chroma:8000` | http://localhost:28000 |

No API keys are needed locally; leave the credential empty. Stop them again with
`docker compose --profile integrations stop qdrant weaviate chroma`.

**A local reranker for testing:** `scripts/dev/lexical-rerank-server.py` is a tiny, dependency-free
Python server implementing the platform's *Custom HTTP* reranker contract with a lexical-overlap
score. Run `python3 scripts/dev/lexical-rerank-server.py` (it listens on port 28991) and add a
Custom HTTP reranker pointing at `http://host.docker.internal:28991/`. It is for exercising the
reranker wizard and test query, not for production ranking.

## 7. Optional: single sign-on (per org)

SSO is configured per organization by its owner, under **Settings → Single sign-on**, with any OIDC
provider. The bundled Gitea makes a convenient local identity provider:

1. Sign in to Gitea at http://localhost:23001 as `platform-bot` (password: `GITEA_ADMIN_PASSWORD`
   in `infra/.env`). Gitea registration is disabled, so create test users under Site
   Administration → User Accounts. Give them an email address in a domain you'll map to your org,
   e.g. `alice@example.local`.
2. Settings → Applications → **OAuth2 Applications**: create one with redirect URI
   `http://localhost:23000/login/oauth2/code/org-<your-org-slug>-oidc`. The SSO settings page shows
   the exact value. Copy the client id and secret.
3. In the platform, **Settings → Single sign-on**: issuer `http://localhost:23001/`, internal IdP URL
   `http://gitea:3000` (the backend can't reach `localhost:23001` from inside Docker), client id,
   client secret, email domains `example.local`. Save; the backend runs OIDC discovery on save.
4. Sign out and enter `alice@example.local` on the login page. You're sent to Gitea, and on return
   the user is created just in time as a `MEMBER` of the org.

For a real IdP (Okta, Entra ID, Google, Keycloak, ...), register the same redirect URI there and
leave the internal URL empty. SAML isn't supported yet.

## 8. Optional: GitHub App

Without a GitHub App the platform works fully: new projects are *gitless* (the platform versions
agents, tools and knowledge bases itself, with the same fork/merge flow), or you can point a
project at the bundled Gitea. The org's GitHub App page shows "not configured".

The **New project** dialog creates gitless projects only; a Gitea-backed project is created through
the API (as an org ADMIN, with the session cookie and `X-XSRF-TOKEN` the UI sends). The seeded
`platform-bot/test-repo` works out of the box:

```bash
curl -X POST http://localhost:28080/api/v1/orgs/$ORG_ID/projects \
  -b "SESSION=$SESSION; XSRF-TOKEN=$XSRF" -H "X-XSRF-TOKEN: $XSRF" -H 'Content-Type: application/json' \
  -d '{"name": "Gitea Bot", "slug": "gitea-bot", "gitProvider": "GITEA",
       "githubRepoOwner": "platform-bot", "githubRepoName": "test-repo"}'
```

(The repo fields keep their `github*` names for every provider.) Creating it commits the main
agent to the repo and registers the push webhook below; every UI edit then becomes a commit there,
and pushes made in Gitea sync back.

To back projects with GitHub repositories:

1. Register a GitHub App with repository *Contents* and *Pull requests* read/write and a webhook
   pointing at `https://<your-host>/webhooks/github` (needs to be reachable from GitHub).
2. Either enter its app id, private key and webhook secret per organization under **Settings →
   GitHub App** (stored encrypted), or set a platform-wide default:
   - save the private key as `infra/secrets/github-app-key.pem` (the directory is mounted read-only
     into the backend; it's gitignored);
   - set `GITHUB_APP_ID` and `GITHUB_WEBHOOK_SECRET` in `infra/.env`;
   - run `docker compose up -d backend`.
3. Install the App on the repositories your projects should use.

Gitea and GitLab projects need no App: creating the project registers a push webhook on its repo
(`/webhooks/gitea` or `/webhooks/gitlab`) pointing at `PLATFORM_GIT_WEBHOOK_BASE_URL` (default in
compose: `http://backend:8080`, right for the bundled Gitea; for GitLab set it to an address
GitLab can reach). If registration fails, the project is still created; add the hook by hand with
the secret from `GITEA_WEBHOOK_SECRET` / `GITLAB_WEBHOOK_SECRET` in `infra/.env`.

## 9. Observability (OpenTelemetry / OpenInference)

No trace backend ships with the stack. The backend exports OpenTelemetry traces over OTLP with
[OpenInference](https://github.com/Arize-ai/openinference) attributes, so any compatible backend
works: Arize Phoenix, Arize AX, Braintrust, Langfuse (run as an external service), Honeycomb,
Datadog, or any OTLP collector. With no exporter and no per-project destination configured,
tracing is a no-op: spans aren't sampled or recorded, nothing is exported, and nothing errors.

**What gets exported.** One trace per chat turn: a root `AGENT` span with `LLM`, `TOOL`, nested
subagent `AGENT`, `RETRIEVER` → `RERANKER` and `EMBEDDING` children. Human handoff actions are `CHAIN` spans (`handoff.start`, nested in the
turn when the `request_human_handoff` tool started it; `handoff.relay`, `handoff.end` and
`handoff.inbound` as their own short traces in the same session) with `handoff.*` attributes.
Attributes use the OpenInference
keys (`openinference.span.kind`, `llm.*`, `input.value` / `output.value`, `tool.*`,
`retrieval.documents.*`, `reranker.*`, `embedding.*`, `session.id` = the conversation id,
`metadata`, `tag.tags`). Secrets are redacted from every exported attribute: environment secret
variables at export time, plus tool parameters bound to a secret.

### Settings (`platform.observability` in the backend's `application.yml`)

| Property | Env var | Default | Meaning |
|---|---|---|---|
| `capture-content` | `OBSERVABILITY_CAPTURE_CONTENT` | `true` | `false`: no message, input, output or document bodies are recorded or exported; only metadata and token counts |
| `allow-private-targets` | `PLATFORM_OBSERVABILITY_ALLOW_PRIVATE_TARGETS` | `false` | Per-project destinations only. Cloud metadata is always blocked; loopback, RFC 1918 and Docker service names are blocked unless `true`. Global exporters are admin-configured and only metadata-blocked |
| `project-name` | `PLATFORM_OBSERVABILITY_PROJECT_NAME` | `platform` | Resource attribute `openinference.project.name` (the Phoenix / Arize project) |
| `service-name` | | `platform-backend` | OTel `service.name` |
| `exporters[n]` | `PLATFORM_OBSERVABILITY_EXPORTERS_<n>_*` | none | Global exporters, see below |

### Global exporters

Each entry of `exporters` has:

- `name`: a label.
- `preset`: fills in the default endpoint and protocol when `endpoint` is blank (table below).
- `endpoint`: the OTLP traces endpoint.
- `protocol`: `http/protobuf` or `grpc`. Defaults to the preset's, else `http/protobuf`.
- `headers`: `k=v,k2=v2`, the `OTEL_EXPORTER_OTLP_HEADERS` format (each pair is split on its first `=`).
- `enabled`: default `true`.
- `capture-content`: default `true`, AND-ed with the global `capture-content`.
- `timeout`: default `10s`.

Every enabled exporter gets its own batch span processor and OTLP exporter, so you can send to
several backends at once. As environment variables (Spring relaxed binding: dashes are removed,
not turned into underscores) they are `PLATFORM_OBSERVABILITY_EXPORTERS_0_NAME`, `..._0_PRESET`,
`..._0_ENDPOINT`, `..._0_PROTOCOL`, `..._0_HEADERS`, `..._0_ENABLED`, `..._0_CAPTURECONTENT`,
`..._0_TIMEOUT`; the next exporter uses `_1_`, and so on.

In Docker, put them in **`infra/observability.env`** (gitignored and optional; the `backend` service
loads it as an `env_file`), then `docker compose up -d backend`. For example, Braintrust:

```bash
# infra/observability.env
PLATFORM_OBSERVABILITY_EXPORTERS_0_NAME=braintrust
PLATFORM_OBSERVABILITY_EXPORTERS_0_PRESET=braintrust
PLATFORM_OBSERVABILITY_EXPORTERS_0_HEADERS=Authorization=Bearer <BRAINTRUST_API_KEY>,x-bt-parent=project_name:<your-project>
```

### Presets (verified against vendor docs 2026-11-26)

| Preset | Default endpoint | Protocols | Headers | Project selection / notes |
|---|---|---|---|---|
| `braintrust` | `https://api.braintrust.dev/otel/v1/traces` (EU: `https://api-eu.braintrust.dev/otel/v1/traces`; self-hosted: `<data-plane-url>/otel/v1/traces`) | http/protobuf (gRPC undocumented) | `Authorization=Bearer <BRAINTRUST_API_KEY>`, `x-bt-parent=project_name:<name>` (or `project_id:<id>`, `experiment_id:<id>`) | `x-bt-parent` picks the project. Maps OpenInference (`openinference.span.kind`, `llm.*_messages`, `input/output.value`, retrieval, reranker, `llm.token_count.*`) and GenAI attributes |
| `phoenix` | `http://localhost:6006/v1/traces` (gRPC: `<host>:4317`) | http/protobuf, grpc | `Authorization=Bearer <PHOENIX_API_KEY>` only when auth is on; optional `x-project-name=<project>` (Phoenix 15.5+) | Otherwise the `openinference.project.name` resource attribute (`PLATFORM_OBSERVABILITY_PROJECT_NAME`). Native OpenInference |
| `arize` (Arize AX) | `https://otlp.arize.com/v1/traces` (gRPC: `https://otlp.arize.com/v1`; EU host `otlp.eu-west-1a.arize.com`) | http/protobuf, grpc | `space_id=<ARIZE_SPACE_ID>`, `api_key=<ARIZE_API_KEY>` | `openinference.project.name` resource attribute. Native OpenInference |
| `langfuse` (external) | `https://cloud.langfuse.com/api/public/otel/v1/traces` (`us.` / `jp.` / `hipaa.cloud.langfuse.com`, or `<host>/api/public/otel/v1/traces` self-hosted) | http/protobuf only | `Authorization=Basic <base64(pk-lf-…:sk-lf-…)>`, `x-langfuse-ingestion-version=4` (without it ingestion can be delayed) | The key pair decides the project. Langfuse maps OpenInference (span kind, messages, model, token counts, `session.id`, `user.id`, `tag.tags`); note it prefers `input.value`/`output.value` over `llm.*_messages` when both are set |
| `honeycomb` | `https://api.honeycomb.io/v1/traces` (EU: `https://api.eu1.honeycomb.io/v1/traces`; gRPC `api.honeycomb.io:443`) | http/protobuf, grpc | `x-honeycomb-team=<API_KEY>` (`x-honeycomb-dataset` only for Honeycomb Classic) | Dataset follows `service.name`. Plain OTel (no LLM-specific UI) |
| `datadog` | `http://localhost:4318/v1/traces` (a Datadog Agent / Collector OTLP receiver) | http/protobuf only | Agentless intake (preview, site-specific URL from Datadog): `dd-api-key=<DD_API_KEY>`; for LLM Observability also `dd-otlp-source=llmobs` | LLM Observability maps OpenInference and GenAI. Per-site agentless hostnames are not listed here because Datadog's docs don't publish them generically |
| `otlp` | `http://localhost:4318/v1/traces` (gRPC: `:4317`) | http/protobuf, grpc | none | Any OpenTelemetry Collector |

Braintrust was not tested live (no API key); its request format (OTLP/HTTP protobuf to
`/otel/v1/traces`, Bearer key, `x-bt-parent`) follows its docs:
[docs.braintrust.dev/integrations/sdk-integrations/opentelemetry](https://docs.braintrust.dev/integrations/sdk-integrations/opentelemetry).

### Per-project destinations

Project admins add destinations of their own on the project's **Observability** page (its own
entry in the sidebar's PROJECT group, and in the ⌘K palette). It's laid out like Models & data: a **Connected** list shows each destination's
last test (passed or failed), whether content capture is on, and an enabled switch, with quick
**Test** and delete actions. Below it is one card per preset (Braintrust, Arize Phoenix, Arize AX,
Langfuse, Honeycomb, Datadog, generic OTLP).

A card opens a full-page wizard at `…/projects/<id>/observability/connect/<preset>`. A saved
destination opens the same wizard prefilled at `…/projects/<id>/observability/<destinationId>`, with Delete.
The wizard has four steps:

1. **Destination:** the name and the endpoint, prefilled from the preset and editable (e.g. for a
   self-hosted Phoenix). Also the region (Honeycomb US/EU, Langfuse EU/US) and the protocol
   (http/protobuf, or gRPC where the vendor accepts it).
2. **Credentials:** labelled fields, from which the backend builds the vendor headers:
   - Braintrust: API key, plus a project name or ID, sent as `x-bt-parent`.
   - Arize AX: space ID and API key.
   - Langfuse: public and secret key, sent as Basic auth.
   - Honeycomb: API key and optional dataset.
   - Phoenix: optional API key and project name.
   - Datadog: API key for agentless intake, and LLM Observability or APM.
   - Generic OTLP: a header editor.

   Values are stored encrypted (AES-GCM) on the destination and never returned. On manage, a
   stored secret shows as "Set", with Replace.
3. **Data:** the capture-content switch, with what is and isn't sent; the environments the
   destination receives spans from (every environment, or a chosen subset); a sample of the
   OpenInference attributes.
4. **Test:** sends one real `platform.test_span` to the unsaved settings. It shows the HTTP result
   in plain words (bad key, wrong endpoint, connection refused, TLS) and where to find the span in
   the vendor's UI.

**Nothing is saved until the test passes.** Create, and any change to the endpoint, protocol or
credentials, need a passing `testRunId` (409 `test_required` otherwise). Enabling or disabling, or
changing content capture, the name or the environments, doesn't need a test.

ADMIN can create, edit, delete and test; MEMBER can read. Spans are routed by the
`platform.project_id` attribute set on each turn's root `AGENT` span and propagated to its
children, so a destination only receives its own project's traces. A destination limited to some
environments also filters on `platform.environment_id`.

A collector on this machine or in Compose (e.g. a local Phoenix at `http://phoenix:6006/v1/traces`)
needs `PLATFORM_OBSERVABILITY_ALLOW_PRIVATE_TARGETS=true` in `infra/.env`, then
`docker compose up -d backend`. Recent `arizephoenix/phoenix` images turn authentication on by
default and answer `401 Invalid token` even without a key; for a throwaway local instance start it
with `PHOENIX_ENABLE_AUTH=false`, on the compose network so the backend can reach it:

```bash
docker run -d --name phoenix --network platform-net -p 26006:6006 -e PHOENIX_ENABLE_AUTH=false arizephoenix/phoenix
```

Then add the Phoenix destination with endpoint `http://phoenix:6006/v1/traces` (UI at
http://localhost:26006).

API (contract: `docs/integrations-contract.md` §6):
- MEMBER: `GET /api/v1/projects/{projectId}/observability-destinations` and `GET .../{id}`.
- ADMIN: `POST .../test` (draft test of an unsaved payload, returns `testRunId`), `POST` and
  `PUT .../{id}` (with `testRunId`), `DELETE .../{id}`, and `POST .../{id}/test` (test a saved
  destination).
- The presets, with their fields and regions: `GET /api/v1/observability/presets`.

### Trace links in the UI

Set `NEXT_PUBLIC_TRACES_URL_TEMPLATE` (a `frontend-next` build arg, e.g. in `infra/.env`) to show
"Open traces" links on the conversations pages. Placeholders: `{traceId}`, `{conversationId}` and
`{sessionId}` (same value as `{conversationId}`), e.g.
`https://your-observability.example.com/sessions/{sessionId}`. Rebuild `frontend-next` after
changing it.

## 10. Host development

Keep the infrastructure in Docker and run the code you're changing on the host. Host processes bind
the same ports as the containers, so stop the containers first:

```bash
cd infra
docker compose up -d postgres gitea gitea-init
docker compose stop backend frontend-next

# backend: host JVM on :28080, reads infra/.env, `local` profile (dev seed on)
backend/scripts/dev-run.sh

# frontend: Next.js dev server on :23000
cd frontend-next
cp env.example.txt .env.local     # first time only
bun install
bun run dev -p 23000
```

`spring-boot-devtools` restarts the backend when classes recompile
(`./gradlew :platform-bootstrap:classes` or your IDE). Resource changes such as Flyway migrations
need a real restart.

After changing backend controllers or DTOs, refresh the frontend's API types:

```bash
cd frontend-next
bun run api:sync    # exports /v3/api-docs from the backend code, rewrites openapi/platform.json + types
bun run api:check   # CI-style: exits 1 if the checked-in snapshot or types are out of date
```

Both run the backend's `OpenApiSnapshotExportIT` (Spring Boot + Testcontainers Postgres): they
need a JDK and a Docker daemon, not the compose stack. `bun run api:check:types` is the offline
variant that only checks the generated types against the checked-in snapshot.

## 11. Tests

```bash
cd backend && ./gradlew build            # compile + unit and integration tests (Testcontainers needs Docker)
cd frontend-next && bun test src         # frontend unit tests
cd frontend-next && npx tsc --noEmit     # type check
```

## 12. Troubleshooting

**A container exits with code 137, or the build dies half way.** That's the OOM killer. Raise
Docker's memory (10 GB is plenty). Running containers have `restart: unless-stopped` and come back
on their own; for a build, run `docker compose up -d --build` again. If one service stays down,
start it alone, e.g. `docker compose up -d backend`.

**The backend image is large (~1.5 GB; the boot jar alone is ~570 MB).** Almost all of it is the
LangChain4j vector-store and reranker modules: ONNX Runtime natives for the local ONNX scorer
(~155 MB), the Google Cloud SDK for Vertex AI (~92 MB), Couchbase, Weaviate, Milvus, Qdrant,
Elasticsearch, Cassandra and more. To trim it, remove the providers you don't need: delete the
dependency in `backend/platform-langchain4j/build.gradle.kts`, its adapter in
`platform-langchain4j/.../integration/adapters`, and set its catalog entry to `COMING_SOON`.
Run `./gradlew :platform-bootstrap:dependencies` to see what each module pulls in.

**"Invalid username or password" with the right password.** After 5 failed attempts a login is
locked for 15 minutes and gets the same generic error. Wait it out, or clear it:
`docker compose exec postgres psql -U platform -d platform -c "DELETE FROM login_attempts;"`.
Tune with `PLATFORM_LOGIN_MAX_FAILURES` and `PLATFORM_LOGIN_LOCK_DURATION` on the backend.

**Changing a `NEXT_PUBLIC_*` value has no effect.** Next.js inlines `NEXT_PUBLIC_*` variables at
build time. In Docker they're build args in `infra/docker-compose.yml` (`frontend-next.build.args`),
so rebuild: `docker compose up -d --build frontend-next`. For host dev, restart `bun run dev`.

**The Ollama connection can't be reached from Docker (Linux).** The `backend` service maps
`host.docker.internal` to the Docker host (`extra_hosts: host-gateway`), so the name resolves on
Docker Desktop and on Linux Docker Engine alike. On Linux, Ollama must also listen on more than
loopback: start it with `OLLAMA_HOST=0.0.0.0:11434` (for the systemd service,
`systemctl edit ollama` and add `Environment="OLLAMA_HOST=0.0.0.0:11434"`). Check from the backend
container with `docker compose exec backend curl -s http://host.docker.internal:11434/api/tags`.

**Webhooks to a local receiver are refused.** Outbound webhooks block loopback and private-network
targets by default (SSRF protection). For a local test receiver, set
`PLATFORM_WEBHOOKS_ALLOW_PRIVATE_TARGETS=true` in `infra/.env` and `docker compose up -d backend`.
Cloud-metadata addresses stay blocked either way.

**A knowledge base URL source is refused ("points to a private network address").** URL sources
get the same SSRF protection: loopback, private-network and Docker-internal hosts
(`localhost`, `postgres`, `backend`, `gitea`, ...) are rejected when the source is saved and again
at every fetch (redirects included). To index an intranet site on a trusted network, set
`PLATFORM_KNOWLEDGE_ALLOW_PRIVATE_SOURCES=true` in `infra/.env` and `docker compose up -d backend`.
Cloud-metadata addresses stay blocked either way. Uploaded files are unaffected; upload the
document instead if the site can't be reached from the backend.

**Starting over.** `docker compose --profile integrations down -v --remove-orphans` deletes every
container and volume (database, Gitea, uploads, the optional vector databases). Then
`docker compose up -d --build`.
