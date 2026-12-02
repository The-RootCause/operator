# Quality and verification

This document summarises how the platform was tested end to end before its public release, what
was shown to work, which security issues were fixed along the way, and what is still open.

## How the platform was verified

Testing ran against a full local stack started from `infra/docker-compose.yml`: the Spring Boot
backend, the Next.js frontend, Postgres with pgvector, a self-hosted OTLP trace backend and Gitea. Nothing in
the AI path was mocked.

- **LLM:** a real local model served by Ollama. Chat used `qwen2.5:3b` and embeddings used
  `nomic-embed-text` (768 dimensions).
- **Vector database:** a real Qdrant instance (the optional `integrations` compose profile).
  Knowledge-base documents were embedded into it and retrieved during chat.
- **Reranker:** a small local scoring server behind the "Custom endpoint" reranker type (see
  [Reproducing](#reproducing)).
- **SSO:** a real OIDC login, with the local Gitea instance as the identity provider. A second,
  non-admin user was provisioned through it, so permissions were tested as both OWNER and MEMBER.
- **Outbound calls:** HTTP tools and webhooks called a public echo service. This made it possible
  to check exactly what the platform sent: URLs, headers and resolved variables.

Each check combined browser automation (at 1280 and 1440 CSS px), direct API calls with the same
session, and direct inspection of Postgres, the Qdrant collections and the raw trace payloads that
the trace backend received.

The work ran as four rounds of **QA → fix → fresh verification**. In each round after the first,
every fix was re-tested by verifiers that had not written it. They worked independently against the
running stack, from the original reproduction steps, and recorded a PASS, PARTIAL or FAIL verdict
with evidence. Anything PARTIAL, plus any new finding, went into the next round's tickets.

| Round | What happened | Outcome |
|---|---|---|
| 1 | A broad feature sweep (a 40-row feature matrix), plus a separate runtime pass that drove real chat turns, tool calls, retrieval, merges and tracing through the API | Matrix: 21 PASS, 16 PARTIAL, 2 FAIL, 1 BLOCKED. Filed 32 QA tickets and 12 runtime tickets. 6 runtime tickets (two of them blockers in gitless merge) were fixed and live-verified within the pass, each with backend regression tests, and one requested endpoint was added. |
| 2 | Fresh verification of all 37 tickets still open (32 QA and 5 runtime) | 29 PASS, 8 PARTIAL. New findings included a critical regression (agents and tools could no longer be created from the UI) and a crashed observability worker. These, plus the PARTIAL leftovers, became 13 round-3 tickets. |
| 3 | Fixes, then fresh verification of 12 tickets, plus regression checks on earlier fixes | 10 PASS, 2 PARTIAL. All regression checks passed. Four new major issues were found: a stale-save refresh that lost edits, a fallback check that always timed out, a crash on an unreachable model connection, and vectors left behind after a knowledge-base source was deleted. |
| 4 | Fixes for the round-3 majors, then fresh verification and a general smoke test | 4 PASS, 1 PARTIAL. All four majors are fixed. The PARTIAL is a minor leftover: one console 404 after a model connection is deleted. |

## What is verified working

This list includes only behaviour that a verifier confirmed against the running stack.

### Sign-in, sessions and access control
- Password login and logout. A wrong password shows an inline error. Sessions survive a page reload
  and a backend restart.
- A signed-out deep link redirects to `/login` and returns to the original page (query string
  included) after password or SSO login. External `next=` targets are ignored.
- Login lockout (see [Security fixes](#security-fixes)).
- Role-based UI: admin-only controls are disabled for members and say why. A 403 shows as "You need
  admin access", never as a misleading empty or "off" state.

### Single sign-on (OIDC)
- A per-organisation OIDC provider, tested with Gitea. The email domain on the login page finds the
  provider, the full redirect chain completes, and the new user is provisioned just-in-time as a
  MEMBER.
- The settings form loads the saved configuration. Saving with the client secret left blank keeps
  the stored secret.

### Organisations, projects and settings
- Org overview, project list and search, and project creation. The slug is generated from the name,
  and a duplicate slug returns a 409 shown on the Slug field.
- Org API keys: create and revoke.
- When no GitHub App is configured, settings report "not configured" cleanly (200, no errors). An
  owner can configure the org's own GitHub App.
- Unknown ids for any resource (agent, tool, environment, conversation, project, org, model) show a
  "not found" page with a link back. The API returns a standard JSON error body.

### Agents and subagents
- Create, edit and delete agents from the UI, in a table view and a flow view.
- The model picker lists only chat models. The API rejects an embedding model for chat with a clear
  400 error.
- Subagents with entry and exit conditions. In chat, the main agent delegates to a subagent, which
  calls its own tools.
- Concurrent edits are detected. A save from an outdated tab gets a 409 and a dialog that can show
  the change. "Refresh" loads the latest version, and the next save keeps both people's edits.
- An incomplete update payload returns a 400 that names the missing field.

### Tools
- HTTP tools: create, edit, delete, parameters, `{{` autocomplete for variables, and test runs.
- Inputs used in the URL path are not repeated in the query string. Other inputs are still
  appended.
- Live tool calls during chat, shown with their real latency. Tool-call history lists each call.

### Knowledge bases, vector databases and rerankers
- URL and uploaded-file sources, re-indexing, and Qdrant storage with `nomic-embed-text`
  embeddings.
- "Test retrieval" uses the same pipeline as a chat turn, including the configured reranker, and
  respects `topK`.
- Deleting a source removes its vectors from Qdrant within seconds. Chat and test retrieval stop
  returning them.
- Rerankers: a custom HTTP endpoint (verified as reachable and used in chat). Verifying a Cohere key
  works, and a bad key fails cleanly with a 401.
- Pinecone wizard: per-environment collection names are consistent between the preview and the
  test. A bad key gives a clean 401 for every environment. Only fake credentials were used, so no
  live Pinecone index was tested.

### Model connections
- The Ollama wizard accepts either the root URL or the `/v1` URL. It discovers models, runs a
  connection test and saves.
- The fallback-model check fails within a few seconds and gives the real reason (for example, a
  401, or a server that can't be reached).
- A new connection never takes over the project defaults silently. Defaults change only on an
  explicit "Make default".
- When a default connection is deleted, the confirmation names the model that will take over. Only
  a model whose last test passed is eligible. If none qualifies, the default is left unset and the
  dialog says so.
- An extra connection can be added for a provider that's already connected. The wizard warns before
  you leave it with unsaved changes. Unreachable saved connections show friendly errors, not a
  crash.

### Chat, conversations, traces and X-Ray
- Chat with the real local LLM from the UI. Tool calls, delegation and knowledge-base retrieval all
  happen live. Sidebar counts update without a reload.
- Conversations: list filters, transcript, trace, X-Ray and event timeline. The timeline shows each
  retrieved passage with its vector score and rerank score.
- OpenTelemetry tracing: each chat turn is one root trace. It holds the model generations (including the
  one after a tool call), the tool spans and any nested subagent invocations.

- Initial conversation state (2026-11-26): `POST …/conversations` takes an optional `state`
  merged over declared defaults and returns the effective state; `GET`/`PATCH
  /api/v1/conversations/{id}/state` read and merge it (MEMBER, outsider 404, audit-logged, each
  change a timeline `STATE_UPDATE`). The first turn's instructions see the seeded values. Invalid
  key/type/size is a 400 with a `field`. The chat modal has an "Initial state" JSON editor.
  Covered by `ConversationInitialStateIT` and `ConversationStateServiceTest`.

### Webhooks
- Create, edit (URL and events), disable and delete. The signing secret can be rotated, and the new
  secret is shown once.
- Real deliveries of `conversation.started`, `message.received` and `message.sent` events, each
  returning HTTP 200.
- Destination URLs are validated (see [Security fixes](#security-fixes)).

### Variables
- Create, edit and delete. Secret values are masked.
- Compare view across environments, with correct "Not set · set in N other envs" hints.
- `.env` import shows a preview first. Existing keys are not overwritten unless you choose to.
  Invalid lines are reported.

### Runtime API (Voiceflow-compatible)
- Runtime API keys (API only).
- `POST /state/user/{userId}/interact` handles `launch` and `text` requests. A bad `versionID` and
  an unsupported request type are rejected. A bogus key gets a 401.
- `state.variables` is honoured (2026-11-26): it seeds the session the request creates and is merged
  into an existing session before the turn runs, with the same validation as the platform API.
- Swagger UI loads the OpenAPI definition through the frontend (146 operations).

### Traffic splits
- Create, edit, toggle and delete rules.
- The enabled splits from one environment can't total more than 100%. This is enforced on the
  server and in the UI.
- One rule per target environment. A duplicate gets a 409, and existing targets are greyed out in
  the picker.

### Environments: fork, merge, conflicts and delete
- Forking copies agents, tools, knowledge bases (including uploaded files, into the fork's own
  storage), variables and webhooks. Secret values are copied still encrypted. Copied webhooks start
  disabled.
- Fork lineage is exposed. Merge previews are requested only between environments that can merge,
  and a child environment defaults to merging into its parent.
- The merge preview shows field-level changes, including tool grants (with their overrides),
  knowledge-base links, subagent edges and knowledge-base sources. An impact summary counts what
  will be added and updated.
- Field-level three-way merge: when each side changed different fields, they merge without a
  conflict. After a merge, the merge base moves forward.
- Conflicts show the conflicting field, are visible from both environments, and can be resolved
  with "Keep yours", "Keep theirs" or "Edit the merged value". The same slug created on both sides
  is reported as a conflict (409), not a server error.
- A merge leaves alone any relations it doesn't touch. Every relation change a merge applies is
  recorded in the audit log.
- Environments can be deleted (admin only), with these safeguards:
  - the default environment is protected;
  - you must type the environment's name to confirm;
  - if other environments were forked from it, you must confirm again;
  - all of its data and vectors are cleaned up, and the delete is recorded in the audit log.

### Audit log
- Entries show names, not ids, for agents, tools, environments, webhooks, subagent links and SSO.
- Search matches the displayed text. Filters are stored in the URL and survive a reload.
- CSV export has a normalised, camelCase `event` column.

### Error handling and UI
- Unknown API routes return 404, a wrong HTTP method returns 405, and malformed input returns 400.
  Unique-constraint violations return 409 without exposing database details.
- The command palette, breadcrumbs, environment switcher and dark mode all work.
- Accessibility: the lists are real tables with column headers, dialogs put focus on their first
  field, and switches have labels.

## Security fixes

- **Secret redaction in tool results.** Before this fix, a secret variable sent by a tool (for
  example a bearer token in an `Authorization` header) could come back in the tool's response. It
  then showed up in the chat stream, the tool-call history, the conversation timeline, the exported
  trace, and the context sent to the model. Now every resolved secret value is replaced with
  `[secret:NAME]` before the tool result leaves the executor. The real value is still sent to the
  upstream API. Verifiers searched every one of those surfaces, plus the raw trace payloads, for the
  plain value and for its URL-encoded, base64, base64url, hex and reversed forms. They found none.
  Redaction also covers secrets placed in query parameters and custom headers.
- **SSRF-safe outbound webhooks.** Webhook URLs are now validated on the server when a webhook is
  created and when it is updated. These targets are rejected with a 400 error on the `url` field:
  - URLs that aren't http(s);
  - link-local and cloud-metadata addresses (`169.254.169.254`, `metadata.google.internal`);
  - loopback addresses, including the decimal form `2130706433` and `[::1]` (unless private targets
    are explicitly enabled);
  - RFC 1918 ranges and IPv6 unique-local addresses;
  - internal container hostnames;
  - `0.0.0.0`;
  - hosts that don't resolve.
- **Knowledge base sources: no server file read, no SSRF (2026-11-26).** Two holes in the JSON
  source API (`POST`/`PUT /api/v1/knowledge-bases/{kbId}/sources`):
  - *Arbitrary file read.* It accepted `sourceType: UPLOADED_OBJECT` with any `uri`, and reindex
    read that path off the server's disk, so any `.txt`/`.md`/`.pdf` on the backend became KB
    content readable through retrieval. Now `UPLOADED_OBJECT` can only come from the multipart
    upload; the JSON API returns 400 for it, and an uploaded source can't be re-typed or
    re-pointed. At read time (and when a fork/merge copies an upload) the path is normalized and
    real-pathed (symlinks followed) and must be inside the uploads root, or that one source fails
    with a logged warning; the rest of the reindex continues. `GIT_FILE` paths must be
    repo-relative (no leading `/`, `..`, `\`, `%`, `?`, `#`).
  - *SSRF.* URL sources were fetched with no address checks: cloud metadata, `localhost`, and
    Docker services (`postgres`, `backend:8080/actuator`, `gitea`) could be indexed and
    read back. They now go through the shared outbound-URL policy (the webhook rules): 400 on field
    `uri` at create/update/batch, plus a fetch-time check with the resolved IP pinned, redirects
    followed by hand with each hop re-checked, http(s) only and a 2 MB cap. Private hosts are
    allowed only with `PLATFORM_KNOWLEDGE_ALLOW_PRIVATE_SOURCES=true`; metadata never.
  - Admin-configured endpoints (model-connection base URLs, vector database / reranker URLs,
    pgvector JDBC URL) must reach private hosts, so they stay allowed, but a cloud-metadata
    address is now refused there too. HTTP tools are unchanged: admin-authored tool calls reaching
    any host are by design.
- **Org authorization.** Every `/api/v1/**` request works out which organisation the resource
  belongs to. A request for an unknown id, one that mixes organisations, or one from a non-member
  gets a **404**, so other organisations' resources can't even be shown to exist. Actions that need
  a higher role get a **403**:
  - ADMIN: projects, environments, merges, traffic splits, webhooks, model configs, API keys and the
    GitHub App;
  - OWNER: SSO.

  This was verified with an outsider (sees no orgs and gets 404s), a member (gets 403 on admin
  actions) and an owner.
- **Login lockout.** After 5 failed logins, that login is locked for 15 minutes. While locked, even
  the correct password gets the same 401 as a wrong one, so an attacker can't tell that the account
  is locked. Unknown logins are throttled in the same way.
- **Session and CSRF.** The session cookie is HttpOnly and SameSite=Lax. Every auth POST requires a
  CSRF token. The session id is rotated at login.
- **Open-redirect protection.** The post-login `next` parameter accepts only paths in the app.
  Absolute and protocol-relative URLs are ignored.
- **SSO account linking.** An SSO login is linked to an existing account only when the identity
  provider reports the email as verified and its domain belongs to the organisation. Otherwise the
  login is refused.
- **No secret values on fork.** Forking an environment declares its secret variables (same keys,
  still secret) without their values; the fork lists them as "needs value" until set.
- **No internal details in errors.** Unexpected exceptions no longer turn into 500 responses that
  leak internals. Constraint names are logged and never returned to the client.

## Known issues and backlog

These items were still open at the end of round 4. Unless marked otherwise, they are minor.

**Gaps and untested areas**
1. *Gap:* an org's own GitHub App can't be disconnected once configured. There is no UI control and
   no DELETE endpoint.
2. *Gap:* projects can't be deleted. There is no API or UI for it.
3. *Untested:* webhook URLs are validated when they are saved. Whether delivery re-resolves the
   host and checks the IP again (protection against DNS rebinding) was not tested.
4. *Coverage:* Pinecone was tested only with fake credentials. Weaviate and Chroma were not part of
   these rounds.

**Audit log**

5. The webhook secret-rotation summary is ungrammatical, and its CSV event
   (`webhookSubscription.rotate_secret`) is not camelCase.
6. GitHub App config, sync-conflict and knowledge-base-source entries still show short ids instead
   of names.
7. Merge-applied rows show a raw entity type and a short id. A tool created through the API is
   labelled "edited tool".
8. A merge that doesn't change an agent's knowledge-base links still writes a no-op audit row for
   them (identical before and after).
9. The Actor filter dropdown can't be operated with the keyboard. The mouse works.

**UI noise and polish**

10. A blocked stale save (409) also logs an uncaught client-side error. The dialog itself works.
11. "Not found" pages for an unknown environment, project or org still fire their child list
    queries, which logs 404s in the console. The page itself renders correctly.
12. After deleting an environment or a model connection, the client fetches the deleted resource
    once more. This logs one 404 and a console error before the redirect.
13. On an unreachable connection, the Models step shows context "—" even though the context size is
    saved.
14. On a tool page, the header "Delete tool" button appears only after the Overview tab is opened.

**Copy**

15. (Fixed) In a project without git, the "New environment" dialog no longer talks about branches or
    shows a Branch field; the API takes `branchName` as optional for a gitless project (a virtual
    name derived from the environment name) and still requires it for a git-backed one.
16. In a project without git, the tool delete dialog mentions "a real git commit".
17. The knowledge-base "Remove this source?" dialog says chunks are removed at the next reindex. In
    fact they are removed immediately.
18. The project overview says "Not forked from main · can't merge into it" for nested forks, but
    doesn't say which environment they can merge into.

**Model behaviour**

19. Small local models (seen with `qwen2.5:3b`) sometimes print a tool call as raw JSON text instead
    of calling the tool. This is the model's behaviour, not a platform regression.

**Documented product gaps (by design for now)**

20. SAML is not implemented; SSO supports OIDC only.
21. There is no member-management API, password reset or change, MFA or self-service signup.
    Members join through SSO, domain auto-join or org creation.
22. (Fixed) Runtime API keys are created, listed (with last use) and revoked on the project's Integrations page.
23. There is one knowledge base per environment.
24. Webhook delivery history is not exposed in the API or UI.
25. (Fixed) Tool grants, knowledge-base links, subagent edges and the handoff switch are part of
    agent.yaml (slug-keyed); in review-gated environments each relation change opens a pull
    request and applies when it merges.
26. (Fixed) `toolRefs`/`knowledgeBaseRefs` on agent create/change replace those sets when sent
    (git and gitless); omitted keeps them.

**Found in the 2026-12-02 end-to-end check (minor, fixed the same day)**

27. (Fixed) The agent graph API's `SubagentNode` carries the edge `mode`; the request-flow card shows
    a `TRANSFER` subagent as "Transfer", a `DELEGATE` one as "Subagent · delegates".
28. (Fixed) An uploaded knowledge-base source is listed under the name it was uploaded with
    (`KbSourceView.displayName`); the stored `<uuid>-guide.md` name stays internal.
29. (Fixed) Function validation reports an embedding-only `modelConfig` as "is not a chat model",
    distinct from "not found".
30. (Fixed) With the default `simple` keyword configuration, keyword search drops the question's
    stopwords (a small multilingual list), so a chunk can't match on "is", "the", "of" alone.
    `keywordLanguage` still selects a language configuration (stemming, its own stopwords).
31. (Fixed) `GET .../knowledge-base` answers 200 with the JSON body `null` for an environment
    without a knowledge base, so its pages log no browser 404.
32. (Fixed) `conversation.ended` webhooks for runtime sessions (V4 end or timeout) carry the
    conversation's root `agentId`.

## Reproducing

See [SETUP.md](../SETUP.md) at the repository root to bring up the stack, the optional
`integrations` profile (Qdrant, Weaviate, Chroma) and a local Ollama with `qwen2.5:3b` and
`nomic-embed-text`.

`scripts/dev/lexical-rerank-server.py` is an optional, test-only reranker. It has no dependencies
beyond the Python standard library and implements the "Custom endpoint" reranker contract. Its score
is the share of the query's content words that appear in the passage. Run it with
`python3 -I scripts/dev/lexical-rerank-server.py`; it listens on port 28991. Then add a Custom
endpoint reranker at `http://host.docker.internal:28991/` with no token. It is lexical, not
semantic, so it exists to prove that reranking runs and changes the order, not to rank well. If it
is down, retrieval falls back to vector order.

Image builds are the memory peak: during testing a container was killed for lack of memory (OOM)
while images were being built. Give Docker enough memory (see SETUP.md). Long-running services use
`restart: unless-stopped`.
