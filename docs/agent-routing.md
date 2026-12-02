# Agent routing, shared prompts and runtime options

How a chat turn moves between agents (delegate vs transfer), how system prompts are composed from
inherited layers, and the per-agent `runtime:` options (inheritance switches, direct-tool mode).
Schema: `V11_1__agent_routing_runtime.sql`.

## Delegate vs transfer edges

A subagent edge (`agent_subagent_edges`) has a `mode`:

| mode | exposed to the parent as | behaviour |
|---|---|---|
| `DELEGATE` (default, every existing edge) | `delegate_to_<child-slug>(task)` | The child runs inside the parent's turn and its output comes back as the tool result (`DelegatingSubagentTool`). |
| `TRANSFER` | `transfer_to_<child-slug>(reason)` | The child becomes the conversation's **active agent**: it answers the same user message in the same turn and keeps answering later turns until it calls `return_to_caller(reason)`. |

`can_delegate` and `is_visible` gate both modes; `entry_condition` is folded into both tool
descriptions. Transfers exist only on top-level turns: a delegated child never gets
`transfer_to_*` tools (the edge is simply not offered there). API: `PUT .../subagents/{childId}`
takes `mode` (`DELEGATE`|`TRANSFER`, omitted = keep); the list returns it. In agent.yaml a
`subagents[]` entry carries `mode: TRANSFER` (omitted for `DELEGATE`). The edge rows themselves are
still Postgres-managed through `SubagentEdgeService.upsertEdge` (one write method); fork copies
and gitless merge carry `mode` (in the fork snapshot only when `TRANSFER`, so existing edges hash as
before).

## The hop loop

`conversations.active_agent_stack` holds the transferred-to agents, bottom first:
`[{agentId, reason, fromAgentId, at}]`; `NULL`/empty means the conversation's own (root) agent is
active. A turn (`ChatExecutionService.streamTurn`) runs as a loop of **hops**:

1. The active agent (top of the stack, else the root) runs against the user message. Its
   `transfer_to_*` / `return_to_caller` tools are registered as LangChain4j *immediate-return* tools,
   so calling one ends the hop without another model round trip. Text streamed before the call is the
   agent's **preface** and is kept.
2. `AgentRouter.afterHop` (pure, unit-tested) decides what happens next, in priority order:
   - **One-shot direct-tool agent**: a `runtime.directTool` agent that is the active, transferred-to
     agent pops itself; its message is the turn's reply, and later turns go back to its caller. It is
     never sticky.
   - **Transfer**: push the target (or, if it is already on the chain, unwind the stack to it) and run
     it as the next hop, answering the same user message.
   - **Return**: pop the active agent; its caller resumes as the next hop.
   - Otherwise the turn ends.
3. **Hop cap**: at most `platform.chat.max-agent-hops` hops per turn (default 4, first one included).
   A transfer requested by the last allowed hop is recorded with `capped: true` and not applied; a
   return is applied but no further hop runs. The user never gets an empty reply when that happens:
   - the turn's reply (`message.done.fullResponse`) is the **last non-empty hop text** (the streamed
     tokens of earlier hops are unchanged);
   - when no hop produced text, the reply is the fallback message: the last hop's agent's
     `runtime.routing.hopCapFallbackMessage`, else the root agent's, else the platform property
     `platform.chat.hop-cap-fallback-message` (default "Sorry, I couldn't complete that just now. Could
     you rephrase or try again?"), streamed as a token and saved as the last agent's assistant message
     with `metadata.source = "hop_cap_fallback"`;
   - a `hop_cap_reached` marker is recorded: the capped routing row's payload carries
     `hopCapReached: {hops, maxHops, agent, fallback}`, the timeline shows a `hop_cap_reached` event
     (`{traceId, agentId, agentSlug, agentName, hops, maxHops, fallback}`) and SSE sends
     `hop_cap_reached` with `{hops, maxHops, agent, fallback}`.

**Errors are attributed to the failing hop's agent.** The error lands on that hop's own `LLM_CALL`
row (so the timeline's `agent_invocation_end` names it — also when the agent could not even be
assembled), and the SSE `error` event is `{message, agent: {id, slug, name}, hop}` (no `agent`/`hop`
when the turn failed before any hop started, e.g. an ended conversation).

Each hop has its own `LLM_CALL` trace row (attributed to its agent) and, when it produced text, its
own assistant message with `metadata.agent = {id, slug, name}`. `message.done.fullResponse` is the
hops' texts joined by a blank line (the V3/V4 compat runtimes use this). A later hop's chat memory is
the pre-turn history (this turn's own rows are excluded, so the user message is never doubled), and
its system prompt gets a per-conversation `## Conversation routing` note ("transferred to you by X.
Reason: …" / "X handed the conversation back to you. Summary: …"). The transfer `reason` is
`{{input.reason}}` for the target's prompt templates (and for its direct-tool templates) for as long
as it stays active; after a return the caller sees `{{input.reason}}` and `{{input.returnedFrom}}`.

Routing changes are `AGENT_TRANSFER` / `AGENT_RETURN` trace rows
(`{fromAgentId, toAgentId, reason, capped, oneShot}`), timeline events `agent_transfer` /
`agent_return`, and SSE events:

| SSE event | data |
|---|---|
| `agent` | `{agent: {id, slug, name}, hop}` at each hop start; tokens until the next `agent` belong to it |
| `agent_transfer` | `{from, to, reason, capped, oneShot}` |
| `agent_return` | `{from, to, reason, capped, oneShot}` |
| `hop_cap_reached` | `{hops, maxHops, agent, fallback}` |
| `error` | `{message, agent?, hop?}` — the failing hop's agent |

Routing tool calls are not emitted as `tool_call.*` events or `TOOL_CALL` rows.

### Active-agent API

- `GET /api/v1/conversations/{id}/active-agent` → `{conversationId, rootAgent, activeAgent, stack:
  [{agent, reason, from, at}]}` (agents as `{id, slug, name}`).
- `POST /api/v1/conversations/{id}/active-agent/reset` → same shape; pops the stack to the root agent,
  records an `AGENT_RETURN` row with `reset: true` and a `conversation.active_agent.reset` audit row
  (org resolved from the environment). Membership comes from the `/conversations/{id}` rule.
- The timeline response carries `activeAgentStack`; message, tool-call and KB-retrieval events carry
  `agentId/agentSlug/agentName` of the agent that handled them.

## Shared instructions and guardrails

Agents have `sharedInstructionsText` and `guardrailsText` (agent.yaml `shared_instructions:` /
`guardrails:`, only written when set). Both are **inherited down the delegate/transfer chain**: a
delegated child gets its parent's layers (via `ExecutionContext.ancestorLayers`), a transferred-to
agent gets the layers of every agent below it on the stack.

`SystemPromptComposer` builds the system prompt in this fixed order, sections separated by a blank
line:

1. the agent's own instructions (no heading; an agent with no layers and no routing note gets exactly
   its rendered instructions, as before);
2. `## Shared instructions` — every effective layer, outermost ancestor first, the agent's own last;
3. `## Guardrails` — same layering;
4. per-conversation sections supplied by the turn (the routing note).

All texts are `{{…}}` templates (`input` = routing input, `state`, `vars`).

**Inheritance switches** (`runtime.inheritSharedInstructions` / `runtime.inheritGuardrails`, default
`true`): walking the chain root → agent, a layer whose switch is `false` discards every layer above it
for that kind — for itself and for everything below it — and keeps its own.

**Stable prefix** (`SystemPromptComposer.composeStablePrefix`, for provider prompt caching): the same
sections, but every per-conversation section — one that references `state.*`, `input.*` or
`system.*`, or a turn-supplied section — moves after the stable ones, each group keeping the fixed
order. With no per-conversation sections the result equals `compose()` and is byte-identical across
conversations of the same agent. The runtime currently uses `compose()`; prompt caching switches the
assembler to `composeStablePrefix()`.

## Runtime options (`AgentRuntimeOptions`)

Stored canonically (key-sorted, nulls dropped) in `agents.runtime_options` (`NULL` = none), written
to agent.yaml as a `runtime:` block only when set, carried by fork snapshots (`runtimeOptions`, only
when set), gitless merge and resync. API: `runtime` on `POST .../agents` and
`PUT .../agents/{id}/changes` — **omitted keeps the current value, `null` or `{}` clears it**, anything
else is validated; errors are 400 `{errorCode, message, field: "runtime.<path>"}` (e.g.
`runtime.directTool.message.default`). `sharedInstructionsText` / `guardrailsText` on PUT: omitted
keeps, `""` clears. Hand-edited YAML that does not validate is stored as written and ignored at
runtime (logged).

```yaml
runtime:
  inheritSharedInstructions: false
  inheritGuardrails: true
  directTool:
    tool: request_human_handoff          # tool name as exposed to the agent (granted tool slug or a built-in)
    arguments:                           # every string leaf is a template
      reason: "{{input.reason}}"
      summary: "{{input.message}}"
    message:                             # a template, or a switch:
      select: "{{state.language}}"
      cases:
        de: "Gleich übernimmt eine Kollegin."
        fr: "Un collègue prend le relais."
      default: "A colleague will take over shortly."
  skills: [refund-policy]                # skills loaded on demand — see docs/skills.md
  routing:
    hopCapFallbackMessage: "Sorry, I couldn't finish that. Could you rephrase?"   # non-blank, ≤ 2000 chars
  retrieval:                             # docs/retrieval.md "Agent runtime options"
    queryTransform: { enabled: true, historyTurns: 3 }
    minRelevance: 0.3
```

`guardrails` (opt-in reply checks on the final reply) is documented in docs/reply-guardrails.md.

Unknown keys are rejected (`runtime.<key>: unknown runtime option`). **Extension point**: each
top-level key is one `Section` entry (parser + canonical writer) in `AgentRuntimeOptions.SECTIONS`
plus a nullable record component. Everything else (storage, YAML, API, fork, merge) carries the
canonical JSON opaquely, so adding a key (`retrieval` was added this way; `guardrails`, `skills`) is a change to that one class
(plus the code that consumes the new typed component).

### Direct-tool mode

`DirectToolChatModel` is a scripted *streaming* model: zero LLM tokens and no model config (such an
agent needs none; `ModelFallbackRetryExecutor.chatSingle` runs it without a model chain).

- First call: exactly one tool call with the rendered `arguments` — `onPartialToolCall`, then
  `onCompleteToolCall` (LangChain4j starts tools from this event when tools run concurrently, as in
  `AgentAssemblerImpl`; without it a tool-only turn failed), then `onCompleteResponse` with
  `FinishReason.TOOL_EXECUTION`.
- Second call (the tool result is in the request): the rendered `message` as one partial response,
  `FinishReason.STOP`.
- Templates see `input.message` (the user message, or a delegated task), the routing input (e.g.
  `input.reason`), `input.toolResult` (the tool output, parsed when JSON) for the message, and live
  `state`/`vars` (state written by the tool is visible to the message).
- The tool must be available to the agent (granted, or a built-in such as `request_human_handoff`
  with handoff enabled); otherwise assembly fails with a clear error.
- As a transfer target it is one-shot (see the hop loop). Knowledge-base retrieval is skipped.

## Ending a conversation from a tool

See docs/functions.md "Reserved state key `end_conversation`".

## Tests

`AgentRouterTest` (hop loop, cap, transfer/return stack, one-shot), `HopLoopRunnerTest`
(transfer in-turn + sticky, return, one-shot direct-tool, `end_conversation`, hop-cap fallback and
last-text reply, hop error attribution, `turn.started` once per turn across hops),
`TurnContextAssemblerTest` (the `[conversation opened]` memory marker), `TurnPersistenceTest`
(`end_conversation` truthiness),
`AgentAssemblerRoutingTest` (immediate-return transfer tool, offered tools, composed prompt),
`SystemPromptComposerTest`, `AgentRuntimeOptionsTest`, `RuntimeOptionsInputTest`,
`DirectToolChatModelTest` (callbacks, switch message, AiServices with concurrent tools),
`AgentYamlRoundTripTest`, `AgentDefinitionWriterTest` (routing fields survive saves).
