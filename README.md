# Agent Platform

An open-source, self-hostable platform for building, testing and running AI agents: an alternative
to Voiceflow. You design agents with instructions, tools, knowledge bases, functions and subagents in a
web UI, try them in a live chat console, promote changes between environments the way you promote code,
and serve them to your own apps through a Voiceflow-compatible runtime API. Everything runs on your
own machines, including the LLM if you want: point it at Ollama, or at any of the hosted providers
it supports.

## Key ideas

- **Git-primary projects, or built-in versioning without git.** A project can be backed by a real
  git repository (GitHub through a GitHub App, a self-hosted Gitea, or GitLab). Agents, tools,
  functions, knowledge bases and skills are files in the repo (YAML, or `SKILL.md` for skills),
  every UI edit becomes a real commit or pull/merge request, and pushes to the repository sync back
  through webhooks. Projects without a repository are *gitless*: the platform versions them itself,
  with the same environment model.
  Postgres is a queryable runtime index, never the source of truth for definitions.
- **Environments are branches.** Fork an environment (`main` → `staging`), change it, see a
  semantic diff and merge it back. Conflicts get a field-level resolution UI. Protected
  environments turn edits into pull requests.
- **The backend owns auth.** Users, sessions, org roles (`OWNER`/`ADMIN`/`MEMBER`), lockout and
  per-org OIDC single sign-on are plain Spring Security in the backend. There is no separate
  identity-provider container to run; plug in Okta, Entra ID, Google, Keycloak, Gitea or any OIDC
  provider per org.
- **Secrets stay secret.** Provider keys and secret variables are AES-GCM encrypted, referenced as
  `secrets.KEY` per environment, and a redaction layer strips credential-shaped strings from model
  output, tool errors and traces.

## Features

**Agents & subagents**
- Instructions, model choice with fallback, tool grants and knowledge-base grants per agent.
- Every environment has a main ("Oracle") agent; other agents become subagents it can delegate to,
  with per-grant access rules.
- Agent routing: a subagent edge either delegates (the child answers inside the parent's turn) or
  transfers (the child takes over the conversation until it hands back), with shared instructions
  and guardrails inherited down the tree, and a configurable fallback reply when the hop cap is hit
  ([docs/agent-routing.md](docs/agent-routing.md)).
- Skills: reusable instruction packs (`skills/<slug>/SKILL.md` plus reference files) that agents
  load on demand, opt-in per agent ([docs/skills.md](docs/skills.md)).
- Reply guardrails: opt-in per-agent checks on the final reply (length, language match, required
  and forbidden patterns, grounding) with an automatic re-prompt
  ([docs/reply-guardrails.md](docs/reply-guardrails.md)).
- System variables: read-only `{{system.*}}` values (current time in the conversation's time zone,
  turn count, ...) with a pinnable clock for replays ([docs/system-variables.md](docs/system-variables.md)).

**Functions**
- Deterministic step pipelines (model calls with structured output, branches, JSONata transforms,
  state updates, tool and webhook calls) that run when a conversation or turn starts, when a
  transcript ends, times out or leaves a handoff, or on demand ([docs/functions.md](docs/functions.md)).

**Tools**
- HTTP, JavaScript (sandboxed with GraalVM), MCP server, Java bean and LangChain4j built-in tools.
- A variable system shared by tools: `{{input.*}}` (the model's arguments), `{{state.*}}`
  (conversation state) and `{{vars.*}}` (environment variables, optionally encrypted secrets).
- Test-run a draft tool definition before saving it.
- Start a conversation with initial `{{state.*}}` values (see [Initial conversation state](#initial-conversation-state)).

**Knowledge bases**
- Sources from files, URLs or the repository; chunking and embedding configuration per KB.
- Pluggable vector databases: built-in pgvector, plus Qdrant, Weaviate, Chroma, Pinecone, Milvus,
  Elasticsearch/OpenSearch and more through LangChain4j adapters.
- Pluggable rerankers (Cohere, Voyage, Jina, a custom HTTP endpoint, ...), with per-agent retrieval
  overrides and a test query that shows the before/after ranking.
- Opt-in hybrid retrieval (vector + keyword search fused with RRF), relevance floors, weak-hit
  detection and an LLM re-ranker ([docs/retrieval.md](docs/retrieval.md)).

**Models & data connections**
- One catalog for language models, vector databases and rerankers, each added through a wizard:
  verify credentials, discover models, run a draft test against your real agent, then save.
- Providers: OpenAI, Anthropic, Azure OpenAI, AWS Bedrock, Google Vertex AI and Gemini, Mistral,
  Hugging Face, IBM watsonx, Ollama, and OpenAI-compatible presets (Groq, DeepSeek, Together,
  OpenRouter, Fireworks, GitHub Models).
- Project defaults for chat and embedding models, per-environment availability, retries, timeouts
  and fallbacks.
- Opt-in prompt caching per model connection, so repeated turns reuse the cached instructions,
  tools and history ([docs/prompt-caching.md](docs/prompt-caching.md)).
- Provider and model brand icons throughout the catalog and pickers.

**Chat, conversations and observability**
- A chat console that streams replies and shows tool calls and subagent delegations live.
- A conversation history with per-turn traces and an X-Ray view of retrieval, tool calls and
  model calls.
- Transcript view with inline steps and on-demand translation of messages into your language
  ([docs/transcript-translation.md](docs/transcript-translation.md)).
- OpenTelemetry traces with OpenInference attributes, exported over OTLP to any backend you
  choose (Arize Phoenix / AX, Braintrust, Langfuse, Honeycomb, Datadog, any OTLP collector), globally
  or per project.

**Integration**
- A Voiceflow-compatible runtime API, both the V3 `POST /state/user/{userId}/interact` and the V4
  session-first runtime (`/v4/sessions`, `/v4/interact`, SSE, Socket.IO, attachments), so existing
  Voiceflow clients only change their base URL ([docs/voiceflow-v4-compat.md](docs/voiceflow-v4-compat.md)).
- Runtime API keys per project, created and revoked on the project's Integrations page.
- Human handoff to your own support desk through Voiceflow's custom handoff contract (see
  [below](#human-handoff-voiceflow-compatible)).
- Traffic splits: route a share of runtime traffic to another environment.
- Outbound webhooks with HMAC signatures and SSRF-safe delivery.

**Administration**
- Organizations, projects and role-based access control.
- Per-org SSO (OIDC), with SSO discovery by email domain and just-in-time provisioning.
- An audit log of every change, with before/after values.
- Org API keys, per-org GitHub App configuration and environment variables.

## Architecture

```
                 browser
                    |
                    v
        +-----------------------+         Ollama / OpenAI / Anthropic / ...
        |  frontend-next :23000 |                   ^
        |  Next.js, shadcn/ui   |                   |
        +-----------+-----------+                   |
          same-origin proxy: /api/v1 /auth /bff /oauth2
                    |                               |
                    v                               |
        +-----------------------+   OTLP   +---------------------+
        |   backend  :28080     |--------->| your trace backend  |
        |  Spring Boot, Java 21 |          | (Phoenix, Braintrust|
        |  LangChain4j, auth    |          |  Langfuse, ...)     |
        +--+--------+-------+---+          +---------------------+
           |        |       |
           v        |       v
   +--------------+ |  +-----------------+     optional "integrations" profile:
   | Postgres     | |  | Gitea :23001    |     Qdrant :26333, Weaviate :28081,
   | + pgvector   | |  | (or GitHub App) |     Chroma :28000
   | :25432       | |  +-----------------+
   +--------------+ |
                    +--> vector DBs / rerankers / tool endpoints
```

- **frontend-next** is the only browser-facing origin. Its server proxies the API and auth paths to
  the backend, so the session cookie stays first-party.
- **backend** is a multi-module Gradle build: `platform-domain`, `-persistence` (JPA, Flyway),
  `-langchain4j` (agent assembly, tools, retrieval), `-application` (use cases, identity),
  `-api` (REST, SSE, security), `-github-sync` / `-gitea-sync` / `-gitlab-sync` (git providers)
  and `-bootstrap` (the Spring Boot app).
- **Postgres** stores the runtime index, users and sessions, conversations, traces and the audit
  log, and is the default vector store.

Full design: [docs/architecture.md](docs/architecture.md).

## Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 21, Spring Boot 3.4, Spring Security, LangChain4j 1.20, Flyway, GraalVM Polyglot (JS tools) |
| Frontend | Next.js 16, React 19, TypeScript, shadcn/ui, Tailwind CSS, TanStack Query/Form, Bun |
| Data | PostgreSQL 16 + pgvector |
| Observability | OpenTelemetry + OpenInference over OTLP (bring your own backend) |
| Git | GitHub App, Gitea (bundled), GitLab, or gitless |
| Deployment | Docker Compose |

## Quickstart

```bash
git clone <this repository> agent-platform && cd agent-platform
infra/scripts/generate-env.sh
cd infra && docker compose up -d --build
```

Open http://localhost:23000 and sign in as `dev` / `dev`. Give Docker at least 8 GB of memory.
Then connect a model: [SETUP.md](SETUP.md) walks through Ollama, the optional vector databases,
SSO, the GitHub App, host development, tests and troubleshooting.

## Initial conversation state

A conversation can start with values for its `{{state.*}}` variables. They are merged over the
environment's declared state variables' defaults and are visible from the first turn: in agent
instructions, tool templates, JavaScript tools' `state` and STATE parameter bindings. Keys must be
identifiers (`[a-zA-Z_][a-zA-Z0-9_]*`); a declared key must match its declared type; undeclared
keys are allowed, up to 100 keys and 64 KB per request; `null` means "no value". Bad input is a
400 with a `field` (`state.<key>`).

Platform API (session cookie + `X-XSRF-TOKEN`, as the UI sends; the chat modal's "Initial state"
editor does this for you):

```bash
curl -X POST http://localhost:28080/api/v1/environments/$ENV_ID/agents/$AGENT_ID/conversations \
  -b "SESSION=$SESSION; XSRF-TOKEN=$XSRF" -H "X-XSRF-TOKEN: $XSRF" -H 'Content-Type: application/json' \
  -d '{"state": {"customer_name": "Ada", "plan": "pro"}}'
# -> {"id": "…", "state": {"customer_name": "Ada", "plan": "pro", "tier": 1}}

# Read, or merge into, a running conversation's state (null removes a key)
curl http://localhost:28080/api/v1/conversations/$CONVERSATION_ID/state -b "SESSION=$SESSION"
curl -X PATCH http://localhost:28080/api/v1/conversations/$CONVERSATION_ID/state \
  -b "SESSION=$SESSION; XSRF-TOKEN=$XSRF" -H "X-XSRF-TOKEN: $XSRF" -H 'Content-Type: application/json' \
  -d '{"state": {"tier": 3, "plan": null}}'
```

Voiceflow-compatible runtime API: `state.variables` seeds the user's session when the request
creates it, and is merged into the existing session's state before the turn runs otherwise.

```bash
curl -X POST http://localhost:28080/state/user/user-42/interact \
  -H "Authorization: $RUNTIME_API_KEY" -H 'versionID: main' -H 'Content-Type: application/json' \
  -d '{"request": {"type": "launch"}, "state": {"variables": {"customer_name": "Ada"}}}'
```

Transcript state API (runtime API key; a transcript is one conversation, `TRANSCRIPT_ID` = the
conversation id). Every response is `{"transcriptId": "…", "variables": {…}, "updatedAt": "…"}`.
A conversation outside the key's project is a 404; a write to an ended conversation is a 409.

```bash
# Read
curl http://localhost:28080/state/transcript/$TRANSCRIPT_ID -H "Authorization: $RUNTIME_API_KEY"

# Merge variables (null removes a key, other keys untouched)
curl -X PATCH http://localhost:28080/state/transcript/$TRANSCRIPT_ID/variables \
  -H "Authorization: $RUNTIME_API_KEY" -H 'Content-Type: application/json' \
  -d '{"tier": 3, "plan": null}'

# Replace the whole state (keys not listed are removed; stack/storage are ignored)
curl -X PUT http://localhost:28080/state/transcript/$TRANSCRIPT_ID \
  -H "Authorization: $RUNTIME_API_KEY" -H 'Content-Type: application/json' \
  -d '{"variables": {"customer_name": "Ada"}}'

# Reset to the environment's declared defaults
curl -X DELETE http://localhost:28080/state/transcript/$TRANSCRIPT_ID -H "Authorization: $RUNTIME_API_KEY"
```

**Schema detection.** Every state payload above (start, `state.variables`, transcript API, PATCH)
is observed in the background: per key, the JSON types seen, a merged shape for objects/arrays with
per-field presence counts, and up to three truncated examples (none for keys that look secret:
`token`, `key`, `secret`, `password`, `auth`, `email`). An undeclared key seen at least
`platform.state.schema-detection.min-occurrences` times (default 3,
`PLATFORM_STATE_SCHEMA_MIN_OCCURRENCES`) shows up under Variables → Conversation state →
"Detected from initializations", where an admin can declare it with the inferred type or dismiss
it. A declared key whose observed type differs from its declaration is shown as a warning.

## Voiceflow V4 compatible runtime

A drop-in for Voiceflow's session-first runtime (`general-runtime.voiceflow.com`): point the
client's base URL at this backend (`http://localhost:28080`, or `http://localhost:23000` through
frontend-next). Create a project runtime API key first (`POST /api/v1/projects/{projectId}/runtime-api-keys`,
admin). `environmentID` is the environment's UUID or its alias (name or branch, case-insensitive,
e.g. `main`). Contract, action semantics and deviations: [docs/voiceflow-v4-compat.md](./docs/voiceflow-v4-compat.md).

```bash
BASE=http://localhost:28080
# 1. Create a session (project API key). A new session for the same userID + environment ends the old one.
curl -s -X POST $BASE/v4/sessions/$PROJECT_ID/environments/main \
  -H "Authorization: $RUNTIME_API_KEY" -H 'Content-Type: application/json' \
  -d '{"userID": "customer-1042", "variables": {"customer_name": "Ada"}}'
# -> {"sessionKey": "vf_sess_…", "transcriptID": "…", "versionID": "v_…"}
# POST $BASE/v4/sessions/$PROJECT_ID (no environment) routes the userID through the traffic split.

# 2. Interact with the sessionKey (launch once, then text/event/intent/action/no-reply/dtmf/file/end)
curl -s -X POST $BASE/v4/interact -H "Authorization: $SESSION_KEY" -H 'Content-Type: application/json' \
  -d '{"action": {"type": "launch"}}'
curl -s -X POST $BASE/v4/interact -H "Authorization: $SESSION_KEY" -H 'Content-Type: application/json' \
  -d '{"action": {"type": "text", "payload": "Where is my order?"}, "variables": {"tier": 3}}'
# -> {"traces": [{"type": "text", "payload": {"message": "…"}}]}   (?debug=true adds debug traces)

# 3. Stream (SSE): completion start/content…/end, then the full text trace, then `event: end`
curl -N -X POST $BASE/v4/interact/stream -H "Authorization: $SESSION_KEY" -H 'Content-Type: application/json' \
  -d '{"action": {"type": "text", "payload": "Tell me a joke"}}'
# event: trace
# data: {"type":"completion","payload":{"state":"start"}}
# event: trace
# data: {"type":"completion","payload":{"state":"content","content":"Why"}}
# …
# event: trace
# data: {"type":"text","payload":{"message":"Why did …"}}
# event: end
# data: {}

# 4. Attachments: upload, then send a file action (images reach vision models, PDFs/text are extracted)
curl -s -X POST $BASE/v4/interact/upload -H "Authorization: $SESSION_KEY" -F file=@invoice.pdf
# -> {"url": "http://localhost:23000/v4/files/<token>/invoice.pdf", "s3Key": "sessions/…", "filename": "invoice.pdf", "mimeType": "application/pdf", "size": 412890}
curl -s -X POST $BASE/v4/interact -H "Authorization: $SESSION_KEY" -H 'Content-Type: application/json' \
  -d '{"action": {"type": "file", "payload": {"text": "Can you check this invoice?", "files": [<the object above>]}}}'

# 5. End the session (end trace + runtime.session.end webhook)
curl -s -X POST $BASE/v4/interact -H "Authorization: $SESSION_KEY" -H 'Content-Type: application/json' \
  -d '{"action": {"type": "end"}}'
```

Errors: 401 missing/invalid sessionKey (or a project key on `/v4/interact`), 404 unknown, expired
or ended session (sliding 30 min inactivity, 24 h max: `PLATFORM_RUNTIME_SESSION_INACTIVITY_TIMEOUT`,
`PLATFORM_RUNTIME_SESSION_TTL`), 409 a second `launch`, 400 a bad action (with `field`); never 402.
Webhook subscriptions can select `runtime.session.start` / `runtime.session.end`, delivered in
Voiceflow's shape `{"type": "...", "data": {sessionID, transcriptID, environmentID, versionID,
projectEnvironmentAlias, endReason}}`. External attachment URLs are fetched SSRF-safely (private
targets need `PLATFORM_RUNTIME_ALLOW_PRIVATE_FILE_URLS=true`; cloud metadata is always blocked).

### Socket.IO (`/v4/interact/socket`)

The same runtime over Socket.IO v4 (Engine.IO 4; `socket.io-client@4` works as-is). It listens on
its **own port**: `http://localhost:28082` (compose publishes the backend container's 8082; a host
run binds 28082, `PLATFORM_RUNTIME_SOCKET_PORT`). It is not on the frontend-next origin, because
Next.js rewrites don't proxy WebSocket upgrades reliably. Polling works cross-origin (CORS echoes
the caller's `Origin`; set `PLATFORM_RUNTIME_SOCKET_ALLOWED_ORIGIN` to pin it).

```js
import { io } from "socket.io-client";
const socket = io("http://localhost:28082", { path: "/v4/interact/socket", transports: ["websocket"] });
let sessionKey = localStorage.getItem("vf_session"); // null the first time
socket.on("connect", () => socket.emit("client.start", {
  userID: "customer-1042", projectID: PROJECT_ID, environmentID: "main", sessionKey,
  authorization: RUNTIME_API_KEY,            // only needed to create a session
  config: { modality: "chat", completionEvents: true, audioEvents: false },
}));
socket.on("client.started", ({ newSessionRequired }) => newSessionRequired
  ? socket.emit("session.create", {})
  : send({ type: "text", payload: "I'm back" }));
socket.on("session.created", (s) => { sessionKey = s.sessionKey; send({ type: "launch" }); });
socket.on("action.status", (s) => console.log(s.status, s.messageID, s.reason)); // accepted | rejected
socket.on("action.trace", ({ messageID, trace }) => console.log(trace));        // messageID null = human agent push
socket.on("session.ended", ({ reason }) => { sessionKey = null; });            // end | replaced | timeout | <your reason>
socket.on("server.restart", ({ action }) => { /* reconnect, then replay `action` if it isn't null */ });
socket.on("error", ({ code, error }) => console.error(code, error));
const send = (action) => socket.emit("action.send", { messageID: crypto.randomUUID(), action });
```

- `client.start` is sent on every (re)connect. A live `sessionKey` of the same project, environment
  and `userID` resumes the session (`newSessionRequired: false`, no key needed). Anything else
  returns `newSessionRequired: true`.
- `session.create` always needs `authorization`, a runtime API key of `projectID`: there is no
  public-widget mode. A browser only sends a key if you put one in the client.
- `action.send` accepts every action of the HTTP runtime, plus an optional `variables`.
  `completion` traces are only sent with `config.completionEvents`.
- While a human agent has the conversation, the agent's messages arrive as `action.trace` with
  `messageID: null`.
- Limits: 5 `action.send` per second per socket, 64 KiB per message (`PLATFORM_RUNTIME_SOCKET_RATE_LIMIT`,
  `PLATFORM_RUNTIME_SOCKET_MAX_MESSAGE_BYTES`). A socket without `client.start` is closed after 30 s;
  an idle socket after 30 min.
- `config.modality: "voice"` returns `error {code: "modality_not_supported"}`, because this platform
  has no speech recognition or synthesis.
- Single instance only: human-agent pushes and `session.ended` are delivered in-process. With
  several backends, use sticky sessions.

## Human handoff (Voiceflow-compatible)

Hand a conversation to your own support desk with Voiceflow's custom handoff contract. Add the
service under **Project → Integrations** (base URL, bearer token, optional default queue; admin).
You get an inbound webhook URL and a one-time secret. Turn on **Allow human handoff** on an agent
to give it the built-in `request_human_handoff(reason, summary)` tool. V4 clients can also send a
`live-agent-handoff` action. While a human owns the conversation, the AI is paused: user messages
(V4 and the built-in chat) go to your service, and the human's messages land in the transcript.

Your service implements three endpoints. Every request carries `Authorization: Bearer <token>`
and `X-Voiceflow-Idempotency-Key`, which stays the same across retries. Each request has a 10 s
timeout and is retried 3 times on 429, 5xx or a timeout.

```http
POST {baseUrl}/conversations
{"endUser": {"externalId": "customer-1042", "name": "Ada", "email": "ada@example.com", "phone": null, "locale": "en"},
 "queueId": "billing",
 "context": {"type": "custom", "summary": "Reason: refund dispute. Last messages: …",
             "transcript": [{"role": "user", "content": "I want a refund", "timestamp": "…"}]},
 "metadata": {"reason": "refund dispute", "trigger": "tool"},
 "voiceflow": {"projectId": "…", "environmentId": "…", "sessionId": "…", "transcriptId": "…", "channel": "api"}}
→ 2xx {"conversationId": "desk-123", "message": "Connecting you to an agent…"}

POST {baseUrl}/conversations/desk-123/messages   {"type": "text", "id": "vf_…", "timestamp": "…", "text": "hello?"}
                                                  {"type": "file", "id": "vf_…", "timestamp": "…", "text": null,
                                                   "file": {"url": "…", "name": "a.pdf", "contentType": "application/pdf", "size": 1200}}
POST {baseUrl}/conversations/desk-123/end        {"timestamp": "…"}
```

Your service sends the human agent's events back to `POST /handoff/webhook/custom`. Authenticate
with the integration's secret, either as `Authorization: Bearer <secret>` or with Voiceflow's
`X-Signature: primary=<base64 HMAC-SHA256(secret, X-Signature-Timestamp + body)>` signature.
Events are deduplicated by `id`.

```bash
curl -X POST http://localhost:28080/handoff/webhook/custom \
  -H "Authorization: Bearer $HANDOFF_SECRET" -H 'Content-Type: application/json' \
  -d '{"projectId": "'$PROJECT_ID'", "events": [
        {"id": "evt-1", "conversationId": "desk-123", "timestamp": "2026-11-26T12:00:00Z", "type": "agent.joined", "agent": {"id": "a-7", "name": "Sam", "avatarUrl": "https://…/sam.png"}},
        {"id": "evt-2", "conversationId": "desk-123", "timestamp": "2026-11-26T12:00:05Z", "type": "message.received", "agent": {"name": "Sam"}, "text": "Hi Ada, I can help."},
        {"id": "evt-3", "conversationId": "desk-123", "timestamp": "2026-11-26T12:01:00Z", "type": "file.received", "agent": {"name": "Sam"}, "file": {"url": "https://…/receipt.png", "name": "receipt.png", "contentType": "image/png"}},
        {"id": "evt-4", "conversationId": "desk-123", "timestamp": "2026-11-26T12:05:00Z", "type": "conversation.ended"}]}'
# -> {"success": true, "applied": 4, "duplicates": 0, "skipped": 0}   (400 invalid · 401 bad secret · 404 unknown project/conversation)
```

The `conversation.ended` event, or a user's `return_to_voiceflow` / `continue_conversation`
action, hands the conversation back to the AI. Handoff base URLs on localhost or a private network
(for example, a mock service on `host.docker.internal`) need `PLATFORM_HANDOFF_ALLOW_PRIVATE_TARGETS=true`.
Webhook subscriptions can select `conversation.handoff.requested`, `.started` and `.ended`. The
full contract is in [docs/voiceflow-v4-compat.md](./docs/voiceflow-v4-compat.md).

## Documentation

| Document | What's in it |
|---|---|
| [SETUP.md](SETUP.md) | Install, ports, first login, connecting an LLM, optional integrations, troubleshooting |
| [docs/architecture.md](docs/architecture.md) | Domain model, backend modules, auth, infra and design rationale |
| [docs/integrations-contract.md](docs/integrations-contract.md) | Wire contract for model, vector-database and reranker connections |
| [docs/functions.md](docs/functions.md), [agent-routing.md](docs/agent-routing.md), [skills.md](docs/skills.md), [reply-guardrails.md](docs/reply-guardrails.md), [retrieval.md](docs/retrieval.md), [prompt-caching.md](docs/prompt-caching.md), [system-variables.md](docs/system-variables.md), [transcript-translation.md](docs/transcript-translation.md), [voiceflow-v4-compat.md](docs/voiceflow-v4-compat.md) | Feature contracts |
| [docs/QUALITY.md](docs/QUALITY.md) | How the platform was verified end to end, security fixes, known issues |
| `CLAUDE.md` files | Contributor notes per area: [root](CLAUDE.md), [backend](backend/CLAUDE.md), [infra](infra/CLAUDE.md), [frontend-next](frontend-next/CLAUDE.md), and per module |

## License

[MIT](LICENSE), Copyright (c) 2026 Agent Platform contributors.

`frontend-next/` started from
[next-shadcn-dashboard-starter](https://github.com/Kiranism/next-shadcn-dashboard-starter), which is
also MIT licensed; its original license is kept at [frontend-next/LICENSE](frontend-next/LICENSE).
UI icons are [Lucide](https://lucide.dev) (ISC); brand/logo credits are in
[frontend-next/README.md](frontend-next/README.md#credits).
