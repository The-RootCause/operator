# Voiceflow V4 runtime compatibility: gap analysis and contract

Goal: a **drop-in replacement** for Voiceflow's V4 session-first runtime. A client written against
`general-runtime.voiceflow.com` should work by changing only the base URL. This document is the
shared contract for the implementing agents.

## Gap analysis (vs. what exists today)

| V4 surface | Today | Gap |
|---|---|---|
| Project API key auth | Runtime API keys (project-scoped, `RuntimeApiKeyPrincipal`) on `/state/**` | Accept the key as the raw `Authorization` value (already the V3 convention). Allow a `VF.DM.`-style prefix in the key format. |
| `POST /v4/sessions/{projectID}/environments/{environmentID}` | — | **Missing.** `environmentID` = env id **or** env alias (branch/name, e.g. `main`). |
| `POST /v4/sessions/{projectID}` (traffic split) | `TrafficSplitResolver` (used by V3 interact) | **Missing endpoint.** Deterministic routing by `userID` exists; reuse it. |
| Session keys | — | **Missing.** Opaque `vf_sess_<random>`, stored hashed; one live session per (userID, resolved env). Creating a new one expires the previous. TTL/inactivity expiry → 404. |
| `transcriptID` / `versionID` | Conversation id; no version concept | `transcriptID` = conversation id. `versionID` = the env's current content version (head blob/commit of the env snapshot, or a stable env-version hash). |
| `POST /v4/interact` (non-streaming) | V3 `/state/user/{userId}/interact` returns a traces array | **Missing.** Response is the `{traces:[…]}` envelope. Auth = `sessionKey`. |
| `POST /v4/interact/stream` (SSE) | Native chat SSE uses our own event format | **Missing.** Voiceflow framing: `event: trace` + `data: {trace}`, completion streaming (`completion` start/content/end), final `event: end`. |
| Request envelope `{action, variables}` | V3 `{request, state}` | **Missing.** `variables` are merged before the turn (reuse `ConversationStateService` validation + schema-detection observation). |
| Actions: `launch`, `text` | Supported in V3 | Port to V4. `launch` on an already-started session → **409**. |
| Actions: `event`, `intent`, `action`, `no-reply`, `end`, `file`, `dtmf`, `live-agent-handoff` | Not supported (no NLU, buttons, events, files or handoff in this codebase) | **Missing.** Map honestly (below). Never silently drop. |
| Trace types: `text`, `choice`, `end`, `completion`, `debug` | V3 emits text (+ debug) | **Missing:** `completion` streaming traces, `end` trace on session end, `choice` (no buttons model yet → only if the agent emits structured buttons). |
| Socket.IO `/v4/interact/socket` | Done (part 3, below) | Was missing. Chat modality (`api`/`chat`) over Socket.IO. **Voice modality is out of scope** (no ASR/TTS in this platform) → `error {code:"modality_not_supported"}`. |
| Custom handoff service (Voiceflow → your service) | Done (part 2, below) | Was missing. Per-project handoff integration config (base URL, bearer token encrypted). Calls `POST /conversations`, `/conversations/{id}/messages`, `/conversations/{id}/end` with `X-Voiceflow-Idempotency-Key`. |
| `POST /handoff/webhook/custom` (agent events back) | Done (part 2, below) | Was missing. Inbound endpoint: `agent.joined`, `message.received`, `file.received`, `conversation.ended` delivered to the session (socket push + transcript). |
| Lifecycle webhooks `runtime.session.start/end` (+ `runtime.call.*`) | Platform webhooks exist (`conversation.started`/`ended`, `message.*`, `tool.called`) | **Missing:** the V4 event names and payload shape. `runtime.call.*` only with voice → not emitted. |
| Errors 401/402/404/409 | Partial | 401 bad/missing sessionKey · 404 expired/unknown session · 409 double launch · **402 never** (self-hosted: no credits). |

## Action mapping (honest semantics in an LLM-agent platform)

| Action | Behaviour |
|---|---|
| `launch` | Starts the session's conversation. `payload` object → merged into variables. Returns the `conversation.started` function messages as `text` traces (no LLM turn), else no traces. Second launch → 409. |
| `text` | A normal user turn. |
| `event` | A user-visible turn whose input is `"[event: <name>]"` plus `label`, so the agent can react. Also recorded as an `EVENT` timeline item. |
| `intent` | A turn with input = `payload.query` (fallback: `intent.name`). Entities are merged into variables under `entities.<name>`. Recorded with intent/entities metadata. |
| `action` (button) | A turn with input = `payload.label`. Path actions are recorded only. |
| `no-reply` | A turn with a system note `"[user did not reply]"`. Configurable per agent later; for now the agent decides. |
| `file` | `payload.text` plus the files actually reach the model (**supersedes** the earlier "URLs listed only, no download" rule): images (png/jpeg/webp/gif) as `ImageContent` for vision models, else a `[image attached: name]` note + debug trace; PDF and text-like files (text/*, csv, json, md) extracted to text, ≤ 50k chars per file with a truncation note; anything else by name and type only. Our own uploads are read from local storage; external URLs only through `OutboundUrlPolicy` + `PinnedHttpFetcher` (SSRF-safe, IP pinned, redirects re-checked, private targets need `PLATFORM_RUNTIME_ALLOW_PRIVATE_FILE_URLS`, metadata always blocked). ≤ 10 files, ≤ 20 MB each, `Content-Type` must match the declared `mimeType`. |
| `dtmf` | Treated as text input (`"DTMF: <digits>"`). |
| `end` | Ends the session: conversation status → ENDED, session key revoked, `end` trace, `runtime.session.end` webhook with `endReason` from the payload. |
| `live-agent-handoff` | If the project has a handoff integration: relay `message` / `file_upload` to the handoff service; `return_to_voiceflow` / `continue_conversation` resume the AI. Otherwise 400 `handoff_not_configured`. |

While a session is HANDED_OVER, `text` actions are relayed to the human agent instead of running the
AI.

## Status of part 1 (V4-HTTP): done

Code: `backend/platform-application/.../runtime/**`, `platform-api` `RuntimeV4Controller` +
`RuntimeSessionAuthenticationFilter`, `V8_1__runtime_sessions.sql`. Details: `backend/CLAUDE.md`
"V4 session runtime". Tests: `RuntimeV4IT` (12 scenarios on a real port + Postgres) and 5 unit
test classes.

| Item | Status |
|---|---|
| `POST /v4/sessions/{projectID}/environments/{environmentID}` (UUID or alias), `POST /v4/sessions/{projectID}` (traffic split) | Done. Path project ≠ key project → 404. |
| Session keys (`vf_sess_` + 32 bytes base62, SHA-256 stored, one live per user + env, `replaced`, sliding TTL 24 h / 30 min idle) | Done. |
| `/v4/interact` (`{traces}`), `/v4/interact/stream` (SSE `event: trace` … `event: end`, `completion` start/content/end, then `text`) | Done. |
| Every action of the mapping table | Done (`launch` greets via `conversation.started` functions, see deviations). |
| `variables` merge + validation (400 with `field`) + schema observation (`v4`) | Done. |
| Errors 401 / 404 / 409, never 402 | Done. |
| `runtime.session.start` / `runtime.session.end` webhooks (subscribable, UI checkboxes) | Done. End reasons: payload reason / `end`, `replaced`, `timeout`. |
| `HandoffPort` seam (default: not configured → 400 `handoff_not_configured`; relay while handed over) | Done; the real implementation is part 2. |
| Attachments: `file` action, `POST /v4/interact/upload` (= `/v4/sessions/upload`), `GET /v4/files/{token}/{filename}`, `visual` traces | Done. |

**`versionID`**: `"v_"` + 24 hex of SHA-256 over every definition of the environment (agents, tools, knowledge bases, functions, skills —
`id:source_blob_sha`, or `updated_at` for gitless rows) plus the main agent id.
Stable for the same content, changes on any definition edit/sync/merge, identical for git-backed
and gitless projects, and not tied to unrelated commits on the branch (which `head_commit_sha` would be).

**Deviations**
- `launch` runs no LLM turn. It returns the conversation's `conversation.started` function messages
  (docs/functions.md "Conversation hooks"; they ran when the session created the conversation) as
  `text` traces, else no traces. Its object payload is merged into the variables (after those
  functions ran, so they don't see it — pass such values as session `variables` instead).
- Only `launch` marks a session started. A `text` before `launch` is allowed, and a later `launch` still works once.
- `debug` traces (tool calls, delegations, attachment notes) only with `?debug=true` or
  `config.debug`; V3 always emits them. A failed turn always yields a `debug` trace with
  `level: "error"` (HTTP 200, the same in both modes) instead of a 5xx.
- Malformed / non-session `Authorization` → 401; a well-formed `vf_sess_…` key that is unknown,
  ended or expired → 404 (Voiceflow does not distinguish "never existed").
- `event` is recorded on the user message (`metadata.v4Action`), not as a separate timeline item
  type. `intent` entities land in one `entities` state variable (`{name: value}`, merged), since
  state keys must be identifiers.
- `visual` traces come from markdown images in the reply or tool results shaped
  `{"type":"image","url":…}`; no dimensions (not known). `carousel` is never emitted: there is no
  structured source for it yet.
- Extracted attachment text is kept for later turns (`metadata.modelInput`), images are not (later
  turns see the `[image attached: …]` note). With knowledge bases linked, an image turn depends on
  LangChain4j's retrieval augmentor accepting multi-content user messages (not covered by tests).
- Uploaded files are public by unguessable URL (like Voiceflow's CDN) and expire with the session
  or after `platform.runtime.files.ttl` (24 h).
- Project keys keep the `rtk_live_` format; any opaque value works as `Authorization`, so no
  `VF.DM.` prefix was added.

## Status of part 2 (V4-HANDOFF): done

Code: `backend/platform-application/.../handoff/**` (`HumanHandoffService` = the real `HandoffPort`, with
`HandoffOutboundDispatcher`/`HandoffRequestBuilder`/`HandoffTransitions`/`HandoffRecorder`,
`CustomHandoffClient`, `HandoffInboundWebhookService`, `HandoffIntegrationService`,
`HandoffToolProvider`, `HandoffEventPublisher`), `platform-api` `HandoffIntegrationController`,
`ConversationHandoffController`, `HandoffWebhookController` + `HandoffWebhookSecurityConfig`,
`V8_2__handoff.sql`. Details: `backend/CLAUDE.md` "Human handoff". Tests: `HumanHandoffIT` (mock
handoff service, mock model, webhook receiver) and 4 unit test classes.

**Outbound (platform → your service)**, base URL + `Authorization: Bearer <token>` +
`X-Voiceflow-Idempotency-Key` (hex `sha256(conversationId|operation|turnId|part)`, identical on
retries). 10 s timeout per attempt; 429/5xx/timeouts/connection errors retried 3 times (0.5 s, 1 s,
2 s); other 4xx fail at once; redirects never followed; the base URL passes `HandoffUrlPolicy`
(private hosts need `PLATFORM_HANDOFF_ALLOW_PRIVATE_TARGETS=true`, cloud metadata always refused).

| Call | Body |
|---|---|
| `POST /conversations` | `{endUser:{externalId, name, email, phone, locale}, queueId, context:{type:"custom", summary, transcript:[{role, content, timestamp}]}, metadata:{reason?, trigger, handoffId}, voiceflow:{projectId, environmentId, sessionId, transcriptId, channel}}` → `{conversationId, message?}` |
| `POST /conversations/{id}/messages` | text: `{type:"text", id:"vf_<key>", timestamp, text}`; one request per file: `{type:"file", id, timestamp, text:null, file:{url, name, contentType, size, expiresAt:null, checksumSha256:null, filename, mimeType}}` |
| `POST /conversations/{id}/end` | `{timestamp}` |

`endUser.externalId` = the V4 `userID` (else the conversation's principal); `name`/`email`/`phone`/
`locale` from the conversation state keys `user_name` (or `name`) / `email` / `phone` / `locale`
(`locale` defaults to `en`). `summary` = the tool/action's summary, else a generated one (reason +
last 3 messages, no LLM call). `transcript` = the last 20 user/assistant/human-agent messages
(`platform.handoff.transcript-turns`). `queueId` = `payload.queueId` or the integration's default.

**Inbound (`POST /handoff/webhook/custom`)** `{projectId, events:[…]}` (1–50 events), authenticated
by **either** `Authorization: Bearer <inbound secret>` **or** Voiceflow's signature:
`X-Signature-Timestamp: <unix s>` (±5 min) + `X-Signature: primary=<base64 HMAC-SHA256(secret,
timestamp + body)>` (`secondary=` also accepted; body = raw bytes or the compact JSON). The secret is
per integration (`hsk_…`, shown once, rotatable) and only authenticates its own project. Responses:
200 `{success:true, applied, duplicates, skipped}`, 400 invalid (the whole batch is validated first),
401 bad credentials, 404 unknown project or every event for an unknown/inactive conversation.
Idempotent by event `id` (`handoff_inbound_events`); `vf_` ids are ignored.

| Event | Effect | Live traces (V4 `{type, payload}`, via `HandoffEventPublisher`) |
|---|---|---|
| `agent.joined` (`agent.name` required) | handoff ACTIVE, agent stored, `conversation.handoff.started` webhook | `{type:"live-agent-handoff", payload:{event:"participant_joined", conversationID, message, agent:{name, id, imageUrl}}}` |
| `message.received` (`text` required) | `human_agent` transcript message (`metadata.humanAgent`); first one also marks ACTIVE | `{type:"text", payload:{message, ai:false, humanAgent:{id, name, avatarUrl}}}` |
| `file.received` (`file.url` http(s) required, else 400) | `human_agent` message with `metadata.attachments:[{url, filename, mimeType, size}]` | image MIME: (optional `text` trace) + `{type:"visual", payload:{visualType:"image", image:url, dimensions:null, canvasVisibility:"full", file, humanAgent}}`; other files: `{type:"text", payload:{message: text or filename, ai:false, file:{url, filename, mimeType, size}, humanAgent}}` |
| `conversation.ended` | handoff ENDED, AI resumes, `conversation.handoff.ended` webhook | `{type:"live-agent-handoff", payload:{event:"chat_ended", conversationID, message, reason}}` |

`file.name`/`contentType` (Voiceflow) and `filename`/`mimeType` are both accepted.

**Runtime actions**: `live-agent-handoff` with `payload.type` `message` (`payload.message`) /
`file_upload` (`payload.files:[{url, filename, mimeType, size}]`) relay to the service;
`continue_conversation` / `return_to_voiceflow` call `/end` and resume the AI (even if `/end` fails);
no `type` (or `start`) starts a handoff (`reason`, `summary`, `queueId`). Starting returns the
service's `message` as a `text` trace (default "Connecting you to a human agent…"); failures come
back as `debug` traces (`payload.type:"handoff"`) and leave the AI in charge. The relayed user
message is persisted by the handoff service (not by V4).

**Deviations**
- Agent messages are `text`/`visual` traces (simple clients render them as-is), not Voiceflow's
  `live-agent-handoff` `message_received`/`file_received` events; join/end are `live-agent-handoff`
  `participant_joined`/`chat_ended`.
- `context.type` is always `custom` with both a summary and the transcript.
- The V4 session id is not known to the agent tool, so a tool-started handoff sends the conversation
  id as `voiceflow.sessionId` and `channel:"chat"`.
- A session that ends (V4 `end` / timeout) does not call the service's `/end`; the handoff stays
  open until `conversation.ended` or a return action.

## Status of part 3 (V4-SOCKET): done

Code: `platform-api` `com.platform.api.socket` (`RuntimeSocketServer`, `RuntimeSocketConnection`),
`RuntimeSessionEndedEvent` (published by `RuntimeSessionService` from every end path). Library:
`com.corundumstudio.socketio:netty-socketio` 2.0.14 (Apache-2.0; serves EIO 4 and 3). Test:
`RuntimeSocketIT`, which runs the real Java `io.socket:socket.io-client` 2.1.2 over WebSocket with
7 scenarios.

**Connect URL**: `io("http://<host>:28082", {path: "/v4/interact/socket"})`. The server is its own
Netty listener in the backend process (container 8082, published 28082). It is not at the API origin:
Next.js rewrites don't proxy WebSocket upgrades reliably, so it gets a port instead of a path on :23000.

| Event | Shape / behaviour |
|---|---|
| → `client.start` | `{userID, projectID, environmentID (UUID or alias), sessionKey\|null, authorization?, config:{modality, completionEvents, debug?}}`. `voice` → `error modality_not_supported`. A bad or other-project `authorization` → `error unauthorized`. |
| ← `client.started` | `{versionID, newSessionRequired}`. `false` only for a live key of the same project + env + userID; resuming needs no project key. `versionID` is `null` when a new session is required and no key was given. |
| → `session.create` | `{variables?}`. Needs the key from `client.start`. **There is no public-widget flag**, so a key is always required. Otherwise `error unauthorized`. |
| ← `session.created` | `{sessionKey, transcriptID, turnID}` (`turnID` is a fresh UUID). |
| → `action.send` | `{messageID, action, variables?}`. Runs the shared `RuntimeInteractService.prepare` + `stream`, so every action, handoff relay and variables work as over HTTP. |
| ← `action.status` | `accepted` after `prepare`, or `rejected` with `reason` = the HTTP error code (`session_already_launched`, `handoff_not_configured`, `unsupported_action`, `BAD_REQUEST`, …) or `session_required` / `session_not_found` / `rate_limited` / `message_too_large`, plus `message`. |
| ← `action.trace` | `{messageID, trace}`. `completion` traces only with `completionEvents`. Human-agent pushes (`HandoffEventPublisher`) carry `messageID: null`. |
| ← `session.ended` | `{reason}` from every end path: the `end` action (its reason, after the `end` trace), `replaced`, and `timeout` (sweeper). It also fires for an HTTP `end` on the same session. |
| ← `server.restart` | `{action}` on graceful shutdown: the socket's in-flight `action.send` (or `null`), for the client to replay after reconnecting. |
| ← `error` | `{code, error}`. |

**Security and limits**: a key is only ever what the client sent. Project/env ownership is checked
as over HTTP (`RuntimeSessionService.create`, plus resume matching project, env and user).
`action.send` is limited by a token bucket of 5/s per socket and a 64 KiB message cap (the transport
frame limit is 2×). A socket is closed after 30 s without `client.start`, or after 30 min idle.
Actions on a socket run strictly in order on a per-socket serial queue (virtual threads).

**Deviations**
- Own port instead of the API origin (see above).
- There is no turn-complete event; the last trace of a turn is `text`/`end`/`debug`.
- `audioEvents` / `audioEncoding` are accepted and ignored.
- Single instance: handoff pushes and `session.ended` are in-process (`InProcessHandoffEventPublisher`,
  a Spring event). With several backends, use sticky sessions. A socket on another instance only
  learns that its session ended on its next `action.send` (`session_not_found`).
- The handoff `SessionContext.channel` stays `"api"` for socket sessions.

## System variables and the replay clock pin

Full contract: [system-variables.md](./system-variables.md).

- **`system.*`** (read-only, computed per message / tool call / function run, never stored in
  state): `vf_now`, `vf_now_utc`, `vf_date`, `vf_time`, `vf_weekday`, `vf_timezone`,
  `vf_epoch_ms`, `conversation_id`, `environment_id`, `turn`, `locale`, `clock_pinned`. These
  replace reading Voiceflow-style `vf_*` built-ins from state: the transcript state API
  (`/state/transcript/{id}`) and V4 `variables` return only raw state.
- **Replay clock pin** — reserved variable keys, accepted only by the requests that **create** the
  conversation, stripped before validation (never stored in state):

  | Key | Value |
  |---|---|
  | `__clock_override` | ISO-8601 instant (`2030-01-02T03:04:05Z` or with an offset): the clock reads this at creation |
  | `__clock_frozen` | boolean: `true` = the clock never advances (default `false` = advances with wall time) |

  - V3 `POST /state/user/{userId}/interact`: in `state.variables`, only when the request creates
    the `(agent, userId)` conversation (first request, or after the previous one ended).
  - V4 `POST /v4/sessions/{projectID}[/environments/{environmentID}]` and Socket.IO
    `session.create`: in `variables` (session creation always starts the conversation).
  - Native API: `clockOverride` / `clockFrozen` body fields of the start endpoints instead.
  - **400 everywhere else**, `field` = the key's path (`state.variables.__clock_override`,
    `variables.__clock_frozen`, …): a V3 request on an existing conversation, V4 `/v4/interact`
    `variables`, `/state/transcript/{id}` PUT/PATCH, `PATCH /api/v1/conversations/{id}/state`,
    native start `state`. Malformed values are 400 with the same field.
- `GET /api/v1/conversations/{id}/system-variables` → `{values, clock}`
  (`clock.mode` = `wall` | `advancing` | `frozen`, plus `override`, `now`, `wallNow`, `createdAt`,
  `timezone`).
- Deviation: Voiceflow has no replay clock; the reserved `__clock_*` names are this platform's
  extension and are never echoed back.

## Implementation split
1. **Agent V4-HTTP:**
   - project-key auth;
   - the sessions model + endpoints (env id/alias + traffic split);
   - session keys (hashed, single-live, TTL);
   - `/v4/interact` + `/v4/interact/stream` with the full action set (except handoff relay, which it stubs through a `HandoffPort` interface);
   - trace mapping;
   - error codes;
   - `runtime.session.start/end` webhooks;
   - migration `V8_1__runtime_sessions.sql`.
2. **Agent V4-HANDOFF:**
   - human handoff:
     - conversation status `HANDED_OVER`;
     - the per-project handoff integration config (+ UI);
     - the outbound custom-handoff client (idempotency keys, retries, SSRF policy for the base URL with the opt-in for private targets);
     - the inbound `/handoff/webhook/custom` (authenticated with a per-integration shared secret / bearer);
   - implements `HandoffPort`;
   - delivers human messages to the transcript + session subscribers;
   - migration `V8_2__handoff.sql`.
3. **Agent V4-SOCKET** (after 1 lands): Socket.IO server on path `/v4/interact/socket`:
   - `client.start`, `client.started`, `session.create`, `session.created`, `action.send`, `action.status`, `action.trace`, `session.ended`, `error`;
   - human handoff messages pushed as traces;
   - chat modality only.

## Mapping our ids
`projectID` = platform project UUID · `environmentID` = env UUID or alias (name/branch) ·
`transcriptID` = conversation UUID · `userID` = caller-provided end-user id (stored on the
conversation/session).
