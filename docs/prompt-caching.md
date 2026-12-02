# Prompt caching

Prompt caching lets a provider reuse the part of a request it has already processed (the agent's
instructions, its tool definitions, the conversation so far) instead of reading it again on every
turn. Repeated turns get cheaper and faster.

It is **opt-in per language-model connection** and **off by default**. With it off, the platform
sends exactly the requests it sent before the feature existed (same bytes, same message order).

## Turning it on

In the model connection wizard, step "Models", under "Limits for every request":

- **Prompt caching**: on or off.
- **Keep cached for**: `5 minutes` (default) or `1 hour`. Only shown for providers that take a
  cache lifetime.

API: `limits.promptCache` on the connection payload
(`POST/PUT /api/v1/projects/{projectId}/model-connections`, see
[integrations-contract.md](./integrations-contract.md) §1):

```jsonc
"limits": { "maxOutputTokens": 2048, "timeoutSeconds": 30, "retries": 2,
            "promptCache": { "enabled": true, "ttl": "5m" } }   // ttl: "5m" | "1h"
```

Absent, `null` or `enabled: false` means off. The setting is part of the draft-test hash, so
turning it on or changing the TTL needs a new passing test before saving. It is stored in
`model_connections.prompt_cache` (migration `V11_3`) and copied onto each chat model of the
connection as `model_configs.params.promptCache`, only while it is on. Embedding models never get it.

## What it does per provider

| Connection provider | How | TTL |
|---|---|---|
| Anthropic | LangChain4j's native `cacheSystemMessages` + `cacheTools` breakpoints (last system block, last tool), plus Anthropic's top-level automatic `cache_control`, which caches the growing conversation. | `5m` / `1h` on every breakpoint |
| OpenAI-compatible, OpenRouter | The request is rewritten for gateways that accept Anthropic-style content-block `cache_control`: the system message (`messages[0]`) and the latest user message become text blocks with a breakpoint. | `5m` / `1h` |
| Amazon Bedrock | LangChain4j's native Converse `cachePoint` (`BedrockChatRequestParameters.promptCaching(AFTER_SYSTEM, ttl)`), placed after the system prompt, which covers tools + system. Only for Claude and Nova model ids (also with a `us.`/`eu.`/`global.` inference-profile prefix); other Bedrock models are left untouched. | `5m`; `1h` for Claude models only |
| OpenAI, Azure OpenAI | The provider caches long prompt prefixes automatically. The request body is not changed; turning caching on only keeps the system message first so the prefix is stable. | not configurable |
| Anything else | Can't be enabled (400). Some presets reject unknown content-block fields. | – |

At most three breakpoints are sent per Anthropic request (tools, system, automatic), under the
provider's limit of four, and they all use the same TTL.

### System message first

Before this feature a turn's memory was rebuilt from the stored conversation (user, assistant, …)
and only then did LangChain4j add the agent's system message, which it appends. From turn 2 the
request went out as `user, assistant, system, user`: the breakpoint on `messages[0]` landed on an
old user message and the cached prefix changed every turn. With caching on,
`SystemFirstChatMemory` returns the system message first on every turn:
`system, user, assistant, …, user`. (Anthropic itself collects system messages into its separate
`system` field, so there the order only mattered for the prefix of OpenAI-shaped requests.)

### Keep the prefix stable

A cache hit needs the prefix to be byte-identical. The system prompt is assembled by
`SystemPromptComposer.composeStablePrefix` (`AgentAssemblerImpl.composeSystemPrompt`), which puts
per-conversation sections last: any instructions / shared-instructions / guardrails section that
references `{{state.*}}`, `{{input.*}}` or `{{system.*}}` (system variables move with the clock on
every message), and the transfer/return routing note of an agent hop. Anything that changes per turn
inside a section still changes that whole section, so it breaks the cache from that point on. Keep volatile values out of the instructions where you can, or near the
end.

The skills block (`runtime.skills`, docs/skills.md) is appended after the composed prompt, so it sits
behind every stable section. Its catalog is static per agent; a skill's full text joins the block only
once the conversation activates it, which changes the tail of the system prompt from that turn on.

## What to expect

- **First turn**: a cache write. The provider bills written tokens at a premium (Anthropic: 1.25x
  for 5 minutes, 2x for 1 hour), so the first turn costs slightly more than without caching.
- **Later turns within the TTL**: a cache read of the prefix (Anthropic bills reads at a small
  fraction of the input price), plus a small write for the newly appended turn. Each read restarts
  the timer.
- **Short prompts don't cache.** Providers have a minimum cacheable prefix (model-dependent,
  roughly 512 to 4096 tokens on Anthropic models, 1024 on OpenAI). Below it nothing is written and
  no error is returned. A short agent prompt with no tools usually won't cache.
- **5 minutes vs 1 hour**: 5 minutes is right when turns in a conversation are usually less than
  5 minutes apart (most chats). 1 hour pays off only when gaps are longer and the conversation
  continues several times.
- Changing instructions, tools, model or the TTL starts a new cache.
- A fallback model has its own cache (caches are per model and provider).

Measured behaviour from the tests (`PromptCacheWireTest`, `SystemFirstChatMemoryTest`): with caching
off the request body is byte-identical to a model without the setting; with it on, removing the
breakpoints gives back the original request; the system message is `messages[0]` on turns 1, 2 and 3
and identical across them. Live hit rates depend on the provider, model and prompt size; check the
numbers below on a real conversation.

## Seeing it work

Cache token counts come from the provider's usage block:

| Provider field | Platform |
|---|---|
| Anthropic `cache_read_input_tokens`, OpenAI `prompt_tokens_details.cached_tokens`, Bedrock `cacheReadInputTokens` | cache read |
| Anthropic `cache_creation_input_tokens`, Bedrock `cacheWriteInputTokens` | cache write (OpenAI reports none) |

Bedrock's module takes one cache-point placement per request, so on Bedrock only the tools + system
prefix is cached, not the growing conversation (unlike Anthropic's automatic breakpoint).

They appear in two places:

- **Traces (OpenInference)** on each `LLM` span: `llm.token_count.prompt_details.cache_read` and
  `llm.token_count.prompt_details.cache_write`. Following OpenInference, `llm.token_count.prompt`
  is then the whole prompt including cached tokens (Anthropic and Bedrock report `input_tokens`
  as the uncached remainder only, so the platform adds the cache counts back). Spans without cache
  counts carry exactly the attributes they had before.
- **The turn's `LLM_CALL` trace row** (conversation trace view): its output gets
  `"promptCache": {"cacheReadTokens": n, "cacheWriteTokens": n}`, summed over the turn's model
  calls, whenever the provider reported them.

If `cacheReadTokens` stays at 0 across turns of the same conversation, something in the prefix is
changing between turns (see "Keep the prefix stable"), or the prefix is below the provider's
minimum.

## Code

`backend/platform-langchain4j`: `cache/PromptCacheConfig`, `cache/PromptCacheRequestRewriter`,
`ChatModelFactoryImpl.bedrockRequestParameters` (Bedrock), `cache/PromptCacheHttpClientBuilder` (wraps LangChain4j's default HTTP client; installed by
`ChatModelFactoryImpl` only when caching is on), `cache/PromptCacheUsage`,
`memory/SystemFirstChatMemory` (used by `AgentAssemblerImpl` when caching is on),
`observability/TracingChatModelListener`. `backend/platform-application`:
`ModelConnectionValidator` (validation), `ModelConnectionMaterializer` (storage, materialization onto model rows),
`chat/TurnPersistence.llmCallOutput`.

## Empty replies after tool calls

Related reliability behaviour of the same model layer (`ModelFallbackRetryExecutor`): a reply with no
text and no tool call counts as a failed attempt. Before anything reached the client, the whole
attempt is retried or falls back. After the turn's tools ran, only the final model request is sent
again (it already contains the tool results), first to the same model up to its retry budget, then
to each fallback model, then the turn fails; no tool ever runs twice, and a re-sent call that asks
for another tool counts as a failed attempt.

## Known limits

- For OpenAI-compatible gateways the cache write count isn't reported (LangChain4j's OpenAI usage
  has only `cached_tokens`).
- Delegated subagents use the same model setting and memory ordering, but their in-memory
  conversation starts fresh per delegation, so only the instructions/tools prefix is reused.
