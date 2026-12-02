# Functions

A **function** is a small, deterministic pipeline of steps that can call preconfigured models with
structured output, branch, transform data, update transcript state, call tools or webhooks, and
return a result. It is not an agent: there is no ReAct loop, no memory, no chat. The step graph is
fixed and auditable.

Functions run:
- **on transcript lifecycle events** (ended, timed out, handoff ended), asynchronously, never
  blocking or failing the lifecycle transition;
- **as synchronous conversation hooks**: `conversation.started` (once, when a conversation is
  created; the output becomes the first assistant message) and `turn.started` (before each user
  turn's first model call; the output's `variables` are merged into state). See
  [Conversation hooks](#conversation-hooks-conversationstarted-and-turnstarted);
- **manually**: "run function X on transcript Y now, with params P" from the UI, the management API
  or the runtime API (runtime API key).

## Definition (git-backed, like agents/tools/knowledge bases)

File: `functions/<slug>/function.yaml` in the environment branch (or the gitless store). Postgres
`functions` is the queryable index, never the source of truth.

```yaml
slug: classify-outcome            # ^[a-z0-9][a-z0-9-]{0,62}$, unique per environment
name: Classify outcome            # display name
description: Tags every finished transcript as resolved or not.
params:                           # optional; manual runs may pass them, lifecycle runs use defaults
  language: { type: string, default: en, description: Output language }
  minScore: { type: number, required: false }
triggers:                         # optional; no triggers = manual only
  - on: transcript.ended          # transcript.ended | transcript.timeout | handoff.ended | conversation.started | turn.started
    when: "$count(transcript.messages) > 2"   # optional JSONata guard; false = run recorded as SKIPPED
startStepId: classify             # optional, defaults to the first step
steps:
  - id: classify
    type: llm
    modelConfig: 6f1c2a4e-…       # same reference form agents use (`model:` in agent.yaml): the raw ModelConfig id (UUID)
    system: You are a QA analyst.  # optional
    prompt: |
      Language: {{ params.language }}
      Transcript:
      {{ transcript.text }}
      Customer tier: {{ state.tier }}
    temperature: 0                # optional overrides
    maxTokens: 800
    output:                       # optional; absent = output is the raw string
      schema:                     # JSON Schema (object at the root)
        type: object
        required: [resolved, reason]
        properties:
          resolved: { type: boolean }
          reason: { type: string }
      retries: 1                  # re-ask on invalid JSON / schema mismatch (default 1, max 3)
    next: route
  - id: route
    type: switch                  # `if` is sugar: { when, then, else }
    cases:
      - when: "steps.classify.resolved = false and state.tier = 'gold'"
        next: escalate
    default: done
  - id: escalate
    type: set_state               # merge into the transcript's state variables
    values:
      needs_followup: true
      followup_reason: "{{ steps.classify.reason }}"
    next: notify
  - id: notify
    type: webhook                 # outbound POST through OutboundUrlPolicy/PinnedHttpFetcher
    url: https://example.com/hooks/followup
    headers: { Authorization: "{{ secrets.FOLLOWUP_TOKEN }}" }   # secrets via CredentialRefResolver
    body: { transcriptId: "{{ transcript.id }}", reason: "{{ steps.classify.reason }}" }
    next: done
  - id: shape
    type: transform               # pure JSONata, output = expression result
    expression: "{ 'resolved': steps.classify.resolved, 'turns': $count(transcript.messages) }"
    next: done
  - id: lookup
    type: call_tool               # existing environment tool by slug, args templated
    tool: order-lookup
    args: { orderId: "{{ state.orderId }}" }
    next: done
  - id: done
    type: end
    output: "{{ steps.classify }}"   # optional; default = last executed step's output
```

### Step types

| type | fields | output |
|---|---|---|
| `llm` | `modelConfig`, `prompt`, `system?`, `temperature?`, `maxTokens?`, `output.schema?`, `output.retries?`, `next?` | parsed JSON (when schema) or string |
| `if` | `when`, `then`, `else?` | `{ "matched": bool }` |
| `switch` | `cases[{when,next}]`, `default?` | `{ "matched": "<case index or default>" }` |
| `transform` | `expression` (JSONata), `next?` | expression value |
| `set_state` | `values` (templated map), `next?` | the merged state |
| `call_tool` | `tool` (slug), `args` (templated map), `next?` | tool result |
| `webhook` | `url`, `method?` (POST), `headers?`, `body?`, `next?` | `{ status, body }` |
| `end` | `output?` (template) | the run's output |

A step without `next` (and not `end`/`if`/`switch`) ends the run with its own output.

As built (backend):
- `modelConfig` is the model config **UUID** (a chat-capable config of the environment's project, or a
  platform-wide one). Validation fails on an unknown/foreign id ("not found") and on an embedding-only
  one ("is not a chat model").
- `call_tool` calls an environment tool by slug; only `HTTP` and `JAVASCRIPT` tools can be called
  (same executors, tool-level param bindings and secret redaction as the tool test-run).
- `webhook` goes through `OutboundUrlPolicy`/`PinnedHttpFetcher` with the webhook policy
  (`platform.webhooks.allow-private-targets`), never follows redirects; a status >= 400 fails the run.
- `secrets.KEY` (dot syntax only) resolves a **secret** environment variable of the run's
  environment; resolved values are replaced by `[redacted]` in every trace, output and error.
- `params`: unknown param names are rejected (400 `field: params` on manual runs).
- `if`/`switch`/`end`: a run that ends on a branch (no match, no else/default) or an `end` without
  `output` returns the last non-branch step's output.
- `$eval` is not allowed in expressions.
- YAML note: `on` is a YAML 1.1 boolean; the parser maps a boolean key back to `on`, and the writer
  emits it quoted (`'on': transcript.ended`).

### Expressions and templates — one language: JSONata

- `when`, `cases[].when`, `transform.expression` are JSONata expressions over the context.
- Strings containing `{{ expr }}` are templates: each `expr` is JSONata. A string that is exactly
  one `{{ expr }}` keeps the expression's JSON type (object/number/bool); otherwise values are
  stringified (objects as JSON) and concatenated.
- Evaluation is bounded (timeout + max depth); no I/O functions exist in JSONata.

### Context

```json
{
  "transcript": { "id": "...", "environmentId": "...", "status": "...", "startedAt": "...",
                  "messages": [{ "role": "user|assistant|tool|system", "content": "...", "createdAt": "..." }],
                  "text": "User: ...\nAssistant: ..." },
  "state":   { "...": "transcript state variables at run start, updated by set_state" },
  "params":  { "...": "validated params with defaults applied" },
  "trigger": { "type": "manual|transcript.ended|transcript.timeout|handoff.ended|conversation.started|turn.started", "reason": "..." },
  "steps":   { "<stepId>": "<that step's output>" },
  "system":  { "vf_now": "...", "vf_date": "...", "turn": 3, "...": "read-only, computed for this run (docs/system-variables.md)" },
  "secrets": "resolvable only inside webhook headers/body and call_tool args"
}
```

`system` is computed right before each run (and for each trigger guard) from the conversation's
clock — the replay clock pin when the transcript has one — and is never written to state; see
[system-variables.md](./system-variables.md). Use `{{ system.vf_date }}` in templates or
`system.turn > 2` in JSONata.

`transcript` is `null` for a manual run without a transcript. `transcript.text` is truncated from the
start to `platform.functions.max-transcript-chars` (default 100000).

## Runs

Every execution is a row in `function_runs`: function id/slug, source commit sha, environment,
conversation id (nullable), trigger, params, status (`RUNNING|SUCCEEDED|FAILED|SKIPPED`), output,
per-step trace (`[{ stepId, type, status, startedAt, finishedAt, durationMs, input, output, error,
usage: { inputTokens, outputTokens } }]`), error, startedAt, finishedAt, triggeredBy.

- Lifecycle runs are idempotent per (function, conversation, trigger) — except `turn.started`, which
  gets one run per function per turn (`V12_6__function_turn_started.sql` excludes it from
  `uq_function_runs_lifecycle`).
- Limits: 50 executed steps, 5 min per run, bounded worker pool; runs still `RUNNING` at startup are
  marked `FAILED` ("interrupted").
- Each run is an OpenInference CHAIN span `function.<slug>` (`session.id` = transcript id) with LLM
  and TOOL child spans, exported through the existing sanitized OTLP pipeline. The span carries
  `function.duration_ms`, `function.steps` and the summed llm-step usage as
  `function.token_count.prompt|completion|total` (custom keys, so trace UIs that sum
  `llm.token_count.*` over child LLM spans don't count twice).
- A `function.run.completed` webhook event is published for every finished run.

## Lifecycle sources

| trigger | fired by |
|---|---|
| `transcript.ended` | V4 session end with reason `end` or `replaced`; `POST /api/v1/conversations/{id}/end` |
| `transcript.timeout` | V4 session inactivity timeout (`RuntimeSessionSweeper`) |
| `handoff.ended` | Human handoff ended (`HumanHandoffService`) |

All go through one in-process `TranscriptLifecycleEvent(conversationId, environmentId, type, reason)`.

## Conversation hooks: `conversation.started` and `turn.started`

Both are **synchronous** (the caller waits), run the environment's functions with that trigger **in
slug order**, and **fail open**: a failing, timed-out or rejected run is recorded `FAILED` and the
conversation/turn goes on. Code: `FunctionHookService` (called from `chat/ConversationStarter` and `chat/HopLoopRunner`).

### `conversation.started`

- Runs when a conversation is created (`ChatExecutionService.startConversation`: native start, the
  Voiceflow V3 interact request that creates the `(agent, userId)` conversation, and V4 session
  creation), **once per conversation** (the lifecycle idempotency index). A false `when` guard is a
  `SKIPPED` run, like the lifecycle triggers.
- Output: a string, or `{ "message": "..." }`. Each such output is saved as an **assistant message**
  with `metadata = { source: "function", trigger: "conversation.started", function: { slug, runId } }`,
  in slug order, and fires the `message.sent` webhook like any other assistant reply (`data`:
  `{role: "assistant", content, source: "function", functionSlug}`). Any other output (or a failed
  run) adds no message.
- Total timeout `platform.functions.conversation-started-timeout` (default `PT10S`) across all of them.
- Returned by every launch path:
  - native `POST .../conversations` → `openingMessages: [{ id, content, functionSlug, createdAt }]`;
  - Voiceflow V3 `launch` (and a `text` request that created the conversation) → `text` traces first;
  - V4 `launch` action → `text` traces (no LLM turn).
- Chat memory: when the history starts with an assistant message, a neutral synthetic user turn
  `[conversation opened]` is put in front of it (providers that require a user-first conversation keep
  working). It is never stored, so never shown in transcripts.

### `turn.started`

- Runs before each user turn's **first** model call — once per user turn, not per agent hop
  (docs/agent-routing.md). The user message is already saved, so it is `transcript.messages[-1]`.
- **One total timeout** for all `turn.started` functions of the turn:
  `platform.functions.turn-started-timeout` (default `PT5S`). A run still going at the deadline is
  cancelled and recorded `FAILED` (`turn.started timeout`); functions not yet started are skipped. The
  turn then continues.
- Output `{ "variables": { "key": value, ... } }` is validated like the state API
  (`ConversationStateService.validateForConversation`) and merged into the conversation state
  (actor `function:<slug>`, `STATE_UPDATE` rows) right after that function finishes — so later
  functions and the model call (the agent is assembled after the hooks) see it. Invalid variables are
  logged and skipped. `set_state` steps work too.
- One run row per function per turn; a false `when` guard records **no** run at all (not `SKIPPED`).
- Tests: `FunctionHookServiceTest` (unit) and bootstrap `FunctionHooksIT` (real Postgres with `V12_6`:
  both start endpoints, slug order, once per conversation, `message.sent`, a false guard recording no
  run, one run per turn, variables in the same turn's prompt, the `[conversation opened]` marker).
- Example: [`docs/examples/functions/conversation-brief/function.yaml`](./examples/functions/conversation-brief/function.yaml)
  (not enabled anywhere; `ExampleFunctionsTest` keeps it valid — `docs/examples` is on
  `platform-application`'s test classpath).

### Reserved state key `end_conversation`

A tool (or anything else that writes conversation state) can end the conversation by leaving
`state.end_conversation` truthy (`true`, a non-zero number, or a string other than `""`, `false`,
`0`, `no`, `off`). After the turn's reply is saved, `TurnPersistence.honourEndConversation` ends the conversation
through `ConversationLifecycleService.end(id, "end_conversation", "runtime:end_conversation")` —
status `ENDED`, the `conversation.ended` webhook, and `transcript.ended` functions — exactly like
`POST /api/v1/conversations/{id}/end`. The key is left in state (functions see why the transcript
ended). A failure here is logged and never fails the turn.

Typical use: a handoff-style tool that escalates to an external desk, e.g. a JavaScript tool ending
with `state.set('end_conversation', true)`, or a direct-tool agent (docs/agent-routing.md) that calls
it and replies with a closing message. Note the built-in `request_human_handoff` does **not** set it:
a live human handoff needs the conversation open.

## API

Management API (session auth, org access like tools):

| Method | Path | Body / notes |
|---|---|---|
| GET | `/api/v1/environments/{envId}/functions` | `FunctionSummary[]` |
| GET | `/api/v1/environments/{envId}/functions/{functionId}` | `FunctionDto` |
| POST | `/api/v1/environments/{envId}/functions` | `{ definition, baseCommitSha?, testRunId }` → change proposal result |
| PUT | `/api/v1/environments/{envId}/functions/{functionId}/changes` | `{ definition, baseCommitSha?, testRunId }` → change proposal result |
| DELETE | `/api/v1/environments/{envId}/functions/{functionId}` | change proposal result |
| POST | `/api/v1/environments/{envId}/functions/validate` | `{ definition }` → `{ valid, errors: [{ path, message }] }` |
| POST | `/api/v1/environments/{envId}/functions/test` | `{ definition, transcriptId?, params?, trigger?, sideEffects? }` → `FunctionRunDto` (not stored, `id`/`functionId` null; `set_state`, `webhook` and `call_tool` are dry by default, `sideEffects: true` runs them) — also returns `testRunId` (always; only a SUCCEEDED test unlocks a save) |
| POST | `/api/v1/environments/{envId}/functions/{functionId}/runs` | `{ transcriptId?, params?, wait? = true }` → `FunctionRunDto` (wait: up to 60 s, else returns RUNNING) |
| GET | `/api/v1/environments/{envId}/functions/{functionId}/runs?limit=&before=` | `FunctionRunSummary[]` |
| GET | `/api/v1/function-runs/{runId}` | `FunctionRunDto` |
| GET | `/api/v1/conversations/{id}/function-runs` | `FunctionRunSummary[]` |
| POST | `/api/v1/conversations/{id}/end` | `{ reason? }` → `{ conversationId, status: "ENDED", alreadyEnded }`; ends the transcript, fires `transcript.ended` (idempotent) |

Create/change follow the existing test-first rule (`TestRunRegistry`): a `testRunId` from
`/functions/test` with the same definition hash, else 409 `test_required`.

As built (backend):
- Create/change/delete responses are the tool ones: create 201 `{id, syncStatus, sourceCommitSha,
  sourceBlobSha}` (202 + `pendingPrUrl` for a protected environment), change/delete 200/202, 409
  `STALE_BASE`. `baseCommitSha` is the `sourceBlobSha` the editor loaded (git blob sha, or the
  gitless version token).
- The test hash covers the environment + the definition (minus `id`); a test run must have
  **succeeded** and is valid 15 minutes.
- The slug is immutable: a change with a different `slug` is 400 `field: slug` (omit it to keep it).
- An invalid definition on test/create/change is 400 `{ errorCode: "INVALID_FUNCTION", message,
  errors: [{ path, message }] }`; `/validate` returns the same errors with 200.
- `runs?limit=` (default 50, max 200) `&before=` (ISO instant, exclusive) — newest first.
- A full worker pool is 429 `functions_busy` (manual/runtime runs); a lifecycle run is recorded FAILED.
- Manual runs and definition changes are audited (`function.run`, `function.change.committed`,
  `function.deleted`, ...). `triggeredBy`: user id, `runtime:<keyPrefix>`, or `system:<trigger>`.
- Test runs are traced but not stored and publish no `function.run.completed`.
- An ended conversation takes no new native chat turns (SSE `error`), the Voiceflow V3 runtime starts a
  new transcript for that user, and the transcript state API answers 409 `CONVERSATION_ENDED`; reads
  and function runs on it keep working. Ending also ends a live handoff (→ `handoff.ended`) and a live
  V4 session (same side effects as the V4 `end` action).

Runtime API (runtime API key, same chain as `/state/transcript/**`):

| Method | Path | Body |
|---|---|---|
| POST | `/state/transcript/{transcriptId}/functions/{slug}/run` | `{ params?, wait? = true }` → `FunctionRunDto` (other project / unknown transcript or slug → 404) |

### DTOs

```ts
type FunctionDefinition = { slug: string; name?: string; description?: string;
  params?: Record<string, { type: 'string'|'number'|'integer'|'boolean'|'object'|'array';
                            required?: boolean; default?: unknown; description?: string }>;
  triggers?: { on: 'transcript.ended'|'transcript.timeout'|'handoff.ended'|'conversation.started'|'turn.started';
                when?: string }[];
  startStepId?: string; steps: FunctionStep[] }            // FunctionStep = the YAML step object

type FunctionSummary = { id: string; environmentId: string; slug: string; name: string | null;
  description: string | null; triggers: string[]; stepCount: number; syncStatus: string;
  updatedAt: string; lastRun: { id: string; status: RunStatus; startedAt: string } | null }

type FunctionDto = FunctionSummary & { filePath: string; definition: FunctionDefinition;
  sourceCommitSha: string | null; sourceBlobSha: string | null }

type RunStatus = 'RUNNING'|'SUCCEEDED'|'FAILED'|'SKIPPED'

type FunctionRunSummary = { id: string; functionId: string | null; functionSlug: string;
  conversationId: string | null; trigger: string; status: RunStatus; error: string | null;
  startedAt: string; finishedAt: string | null; durationMs: number | null }

type FunctionRunDto = FunctionRunSummary & { environmentId: string; params: object;
  output: unknown; steps: StepTrace[]; sourceCommitSha: string | null; triggeredBy: string | null;
  testRunId?: string }

type StepTrace = { stepId: string; type: string; status: 'SUCCEEDED'|'FAILED'|'SKIPPED'|'DRY';
  startedAt: string; finishedAt: string; durationMs: number; input: unknown; output: unknown;
  error: string | null; usage: { inputTokens: number; outputTokens: number } | null }
```
