# System variables and the replay clock

## `system.*` — read-only, computed

`system` is a fourth variable namespace next to `input`, `state` and `vars`. Its values are
**computed by the platform, never stored**: conversation `state` contains only what callers, tools
and functions wrote (no computed keys). Every reader gets a fresh computation:

| Where | When it is computed | Syntax |
|---|---|---|
| Agent instructions, grant `descriptionOverride`, tool `triggerGuidance`, subagent entry condition | once per message (turn assembly) | `{{system.vf_now}}` |
| Subagent exit condition | per delegation call | `{{system.vf_now}}` |
| HTTP tool `url` / `headers` / `body` | per tool call | `{{system.vf_now}}` |
| JavaScript tools | per tool call | global `system` (deep-frozen object) |
| Param bindings (tool-level or grant-level) | per tool call | `{"source": "SYSTEM", "key": "vf_now", "fallback"?: …}` |
| Functions (`llm` prompts, templates, JSONata, `when` guards) | per run | context field `system` (`{{ system.vf_date }}`, `system.turn > 2`) |
| API | per request | `GET /api/v1/conversations/{id}/system-variables` |

| Name | Value |
|---|---|
| `vf_now` | Current time, ISO-8601 with the offset of `vf_timezone`, second precision (`2030-01-02T04:04:05+01:00`) |
| `vf_now_utc` | The same instant in UTC (`2030-01-02T03:04:05Z`) |
| `vf_date` | Local date `yyyy-MM-dd` |
| `vf_time` | Local time `HH:mm` (24 h) |
| `vf_weekday` | Local weekday, English (`Wednesday`) |
| `vf_timezone` | IANA zone id used for the local values |
| `vf_epoch_ms` | Epoch milliseconds (number) |
| `conversation_id` | Conversation (transcript) id, `null` without one (standalone tool test-run, manual function run without transcript) |
| `environment_id` | Environment id |
| `turn` | Number of user turns the AI has received: user messages, excluding messages relayed to a human agent during a handoff. The user message is stored before the agent is assembled, so during a turn this is its 1-based number (prompt and tool calls alike); `0` before the first one. Agent hops/transfers and delegations inside a turn never change it |
| `locale` | The user's locale when known (state key `locale`, a non-blank string), else `null` |
| `clock_pinned` | `true` when the conversation runs on a replay clock pin |

**Time zone**: the state key `timezone` when it holds a valid IANA zone id (seed it at start, e.g.
`{"state": {"timezone": "Europe/Paris"}}`), else `platform.system-variables.default-timezone`
(`PLATFORM_SYSTEM_VARIABLES_DEFAULT_TIMEZONE`, default `UTC`). There is no per-environment or
per-agent time zone setting today.

**JavaScript**: `system` is defined as a non-writable, non-configurable global holding a
deep-frozen object. Assignments (`system.vf_now = …`, `system = …`, `delete system.turn`) are
silently ignored in sloppy mode and throw a `TypeError` in strict mode (the tool call then fails and
no staged `state.set` is persisted).

**Prompt caching**: a `{{system.*}}` placeholder in agent instructions makes the system prompt
different for every message (the clock moves), so it can never hit a cached stable prefix. The
platform itself never injects system variables into the system prompt. Where caching matters, keep
the instructions static and read time in tools/bindings/functions instead, or pass it in the
user-side/per-turn context.

**Code**: `com.platform.domain.SystemVariables` (names), `platform-application`
`clock/SystemVariablesService` (computation) and `clock/ConversationClock` (the single source of
"now"), `ToolVariablesPort.loadSystemVariables` (the seam into `platform-langchain4j`),
`VariableResolver` (the `system` namespace), `FunctionRunInput.system`.

## Replay clock pin

A conversation can be started on a pinned clock, e.g. to replay a transcript "as of" a past or
future date deterministically. Columns `conversations.clock_override` (instant) and `clock_frozen`
(`V11_2__conversation_clock.sql`); set **only at creation**.

- **Advancing** (default): `now = clock_override + (wall now − created_at)`.
- **Frozen** (`clockFrozen: true`): `now = clock_override` (or `created_at` when frozen without an
  override).
- **Wall clock** when neither is set.

Every time value the model, tools and functions see (`system.*`) reads this clock.

| API | How to pin |
|---|---|
| `POST /api/v1/environments/{envId}/agents/{agentId}/conversations`, `POST /api/v1/environments/{envId}/conversations` | body `{"state": {…}, "clockOverride": "2030-01-02T03:04:05Z", "clockFrozen": true}`; 400 `field: clockOverride` (not an ISO-8601 instant, with `Z` or an offset) / `clockFrozen` (not a boolean) |
| Voiceflow-compatible V3 `POST /state/user/{userId}/interact` | reserved keys in `state.variables`: `__clock_override`, `__clock_frozen` — stripped (never stored in state), honoured only when that request creates the conversation |
| V4 `POST /v4/sessions/...` (and Socket.IO `session.create`) | the same reserved keys in `variables`; session creation always creates the conversation |

**Every other writer is rejected with 400** (`field: <path>.__clock_override|__clock_frozen`,
"reserved: … only … when the conversation is created"): native start `state`,
`PATCH /api/v1/conversations/{id}/state`, `/state/transcript/{id}` PUT/PATCH, V4 interact
`variables`, a V3 request that hits an existing conversation, function `set_state`. A JavaScript
tool's `state.set('__clock_override', …)` fails the tool call.

`GET /api/v1/conversations/{id}/system-variables` (MEMBER, outsider/unknown → 404):

```json
{
  "values": { "vf_now": "2030-01-02T04:04:05+01:00", "vf_now_utc": "2030-01-02T03:04:05Z",
              "vf_date": "2030-01-02", "vf_time": "04:04", "vf_weekday": "Wednesday",
              "vf_timezone": "Europe/Paris", "vf_epoch_ms": 1893553445000,
              "conversation_id": "…", "environment_id": "…", "turn": 1, "locale": "fr-FR",
              "clock_pinned": true },
  "clock": { "mode": "frozen", "pinned": true, "frozen": true,
             "override": "2030-01-02T03:04:05Z", "now": "2030-01-02T03:04:05Z",
             "wallNow": "2026-12-01T20:00:00Z", "createdAt": "2026-12-01T19:59:58Z",
             "timezone": "Europe/Paris" }
}
```

`clock.mode` is `wall` | `advancing` | `frozen`.

## UI

- Conversation view header: **System variables** button → read-only card with the clock and every
  value (refreshable).
- `{{` autocomplete in prompt/template editors (agent instructions, tool templates, subagent
  conditions) lists `system.*` as its own group; the Functions editor has `system.*` insert chips.
- Tool-level (tool editor) and grant-level param bindings offer a **System variable** source.
- The chat/test modal's **Initial state** panel has a clock pin: a *Clock override* date-time (local
  time, sent as a UTC instant) and a *Frozen* switch, sent as `clockOverride`/`clockFrozen` on the
  start request (400s on those fields are shown inline).

## Tests

`ConversationClockTest` (advance vs frozen), `SystemVariablesServiceTest` (freshness, formats, time
zone/locale/turn), `ReservedClockKeysTest` (strip/parse/400 fields), `FunctionEngineTest`
(function context), `SystemVariablesToolTest` (fresh per tool call for JS/HTTP/bindings, frozen JS
global, strict-mode failure, reserved `state.set`, template engine), bootstrap
`ConversationClockIT` (endpoint shape, prompt rendering, creation-only 400s, V3 reserved keys,
`turn` = user turns regardless of extra model calls/hops and relayed messages), `RuntimeV4IT` (V4
session create pins + strips, interact 400, malformed 400) and `RuntimeSocketIT` (Socket.IO
`session.create` pins, `action.send` variables rejected). Frontend: `system-variables.test.ts`,
`initial-state.test.ts` (clock pin request).

The OpenAPI snapshot (`frontend-next/openapi/platform.json`) and its generated types are refreshed
with `bun run api:sync` in `frontend-next/` (see SETUP.md).
